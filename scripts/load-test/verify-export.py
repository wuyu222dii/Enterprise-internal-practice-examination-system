"""Check the synthetic XLSX in memory, independent of the management summary API."""
import io
import json
import os
import re
import sys
import urllib.request
import xml.etree.ElementTree as ET
import zipfile


def rows(workbook, number):
    with workbook.open(f"xl/worksheets/sheet{number}.xml") as stream:
        for _, row in ET.iterparse(stream):
            if not row.tag.endswith("}row"):
                continue
            if row.get("r") != "1":
                # The existing SXSSF exporter writes inline strings and numeric cells.
                yield {cell.attrib["r"][0]: "".join(cell.itertext()) for cell in row}
            row.clear()


def score(index, attempt):
    if os.environ.get("LEGACY_EXPORT_FIXTURE") == "1":
        return 50 + (index + attempt) % 50
    return 60 + index % 40 if attempt == 10 else 50 + (index + attempt) % 10


def verify(workbook):
    names = [s.get("name") for s in ET.fromstring(workbook.read("xl/workbook.xml")).findall(".//{*}sheet")]
    if names != ["官方成绩汇总", "全部尝试明细"]:
        raise ValueError("Unexpected workbook sheets")
    employees = {f"CAP{i:05}": i for i in range(1, 2001)}
    official = {no: max(range(1, 11), key=lambda n: score(i, n)) for no, i in employees.items()}
    details = {(no, n) for no in employees for n in range(1, 11)}
    for row in rows(workbook, 2):
        no, n = row["B"], int(float(row["E"]))
        details.remove((no, n))  # a duplicate or unassigned attempt fails
        points = score(employees[no], n)
        if (row["G"] != "是" or row["H"] != ("是" if n == official[no] else "否")
                or [float(row[k]) for k in "PRST"] != [points, points, 99 - points, 1]):
            raise ValueError(f"Attempt mismatch {no}/{n}")
    for row in rows(workbook, 1):
        index = employees.pop(row["B"])
        attempt = official[row["B"]]
        points = score(index, attempt)
        if ([float(row[k]) for k in "FGIMN"] != [points, 100, attempt, 10, 10]
                or row["H"] != ("通过" if points >= 60 else "未通过")):
            raise ValueError(f"Summary mismatch {index}")
    if employees or details:
        raise ValueError(f"Missing summaries={len(employees)} attempts={len(details)}")
    print("Verified 2000 official scores and 20000 attempts with 100 answer counts each")


if __name__ == "__main__":
    job = sys.argv[1]
    if not re.fullmatch("exp_[a-f0-9]{16}", job):
        sys.exit("Missing or invalid export job")
    base = os.environ["BASE_URL"].rstrip("/")
    credentials = {"employeeNo": "CAPADMIN", "clientType": "adminWeb",
                   "password": os.environ.get("ADMIN_PASSWORD", "Admin@123")}
    login = urllib.request.Request(base + "/auth/login", data=json.dumps(credentials).encode(),
                                   headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(login, timeout=60) as response:
        token = json.load(response)["data"]["token"]
    download = urllib.request.Request(f"{base}/admin/exports/{job}/download")
    download.add_unredirected_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(download, timeout=60) as response:
        with zipfile.ZipFile(io.BytesIO(response.read())) as archive:
            verify(archive)
