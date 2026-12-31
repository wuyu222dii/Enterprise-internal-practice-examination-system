"""OPS-01 simulated calendar-month report. Run with --demo or pass a scenario JSON path.

Inputs use ISO timestamps with an explicit offset. Failure intervals are *continuous*
outages confirmed by monitoring or request results, not individual rejected requests.
Minutes without an outage in this simulation are assumed healthy. This is not a
measurement of a live month. Use --demo-input for a runnable example.
"""
import argparse
import json
from datetime import datetime, timedelta, timezone
from pathlib import Path
from zoneinfo import ZoneInfo

CAPABILITIES = ("login", "resume", "save", "submit")
MINUTE = timedelta(minutes=1)


def instant(value):
    parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    if parsed.tzinfo is None:
        raise ValueError("Each timestamp needs a UTC offset")
    return parsed.astimezone(timezone.utc)


def interval(row):
    start, end = instant(row["start"]), instant(row["end"])
    if end <= start:
        raise ValueError("Interval ends must be later than their starts")
    return start, end


def merge(intervals):
    merged = []
    for start, end in sorted(intervals):
        if merged and start <= merged[-1][1]:
            merged[-1] = (merged[-1][0], max(merged[-1][1], end))
        else:
            merged.append((start, end))
    return merged


def report(data):
    zone = ZoneInfo(data["timezone"])
    first = datetime.strptime(data["month"], "%Y-%m").replace(tzinfo=zone)
    next_month = (first + timedelta(days=32)).replace(day=1)
    begin, end = first.astimezone(timezone.utc), next_month.astimezone(timezone.utc)
    total = (end - begin) // MINUTE

    def minutes(start, stop, *, whole=False):
        # A qualifying failure marks each affected minute. Only whole maintenance
        # minutes are removed, so a partly monitored minute remains accountable.
        left = max(start, begin) - begin
        right = min(stop, end) - begin
        lo = -(-left // MINUTE) if whole else left // MINUTE
        hi = right // MINUTE if whole else -(-right // MINUTE)
        return range(lo, hi)

    windows = [interval(row) for row in data["publishedExamWindows"]]
    allowed = []
    for row in data["maintenance"]:
        start, stop = interval(row)
        if start - instant(row["announcedAt"]) < timedelta(hours=24):
            continue
        if not any(start < b and stop > a for a, b in windows):
            allowed.append((start, stop))
    excluded = {i for a, b in merge(allowed) for i in minutes(a, b, whole=True)}
    failed = {capability: [] for capability in CAPABILITIES}
    for row in data["monitorFailures"] + data["requestFailures"]:
        failed[row["capability"]].append(interval(row))
    unavailable = set()
    for intervals in failed.values():
        for a, b in merge(intervals):
            if b - a > timedelta(seconds=30):
                unavailable.update(minutes(a, b))
    unavailable -= excluded
    measured = total - len(excluded)
    if not measured:
        raise ValueError("No minutes in scope")
    available = measured - len(unavailable)
    return {
        "simulated": True, "month": data["month"], "timezone": data["timezone"],
        "calendarMinutes": total, "excludedMinutes": len(excluded), "measuredMinutes": measured,
        "availableMinutes": available, "unavailableMinutes": len(unavailable),
        "availabilityPercent": round(100 * available / measured, 6),
        "targetPercent": 99.9, "met": 1000 * available >= 999 * measured,
    }


def demo():
    def row(start, stop, capability="save"):
        return {"capability": capability, "start": "2026-06-02T" + start + "+08:00",
                "end": "2026-06-02T" + stop + "+08:00"}

    def maintenance(start, stop, notice):
        return dict(start="2026-06-02T" + start + "+08:00", end="2026-06-02T" + stop + "+08:00",
                    announcedAt="2026-06-01T" + notice + "+08:00")

    return {
        "month": "2026-06", "timezone": "Asia/Shanghai",
        "publishedExamWindows": [{"start": "2026-06-02T04:00:30+08:00", "end": "2026-06-02T06:00:20+08:00"}],
        "maintenance": [maintenance("02:00", "02:10", "02:00"), maintenance("03:00", "03:01", "03:01"),
                        maintenance("04:00", "04:01", "03:00")],
        "monitorFailures": [row("01:00:00", "01:40:00"), row("02:00:00", "02:10:00", "resume"),
                            row("03:00:00", "03:01:00", "submit"), row("04:00:00", "04:01:00", "login"),
                            row("07:00:00", "07:00:30", "login"), row("08:00:00", "08:00:20", "save")],
        "requestFailures": [row("01:15:00", "01:20:00", "resume"), row("08:00:20", "08:00:31", "save")],
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--demo", action="store_true")
    group.add_argument("--demo-input", action="store_true")
    group.add_argument("--scenario", type=Path)
    args = parser.parse_args()
    scenario = json.loads(args.scenario.read_text(encoding="utf-8")) if args.scenario else demo()
    print(json.dumps(scenario if args.demo_input else report(scenario), indent=2))
