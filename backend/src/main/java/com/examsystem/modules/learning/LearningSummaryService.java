package com.examsystem.modules.learning;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.modules.learning.LearningHistory.Event;
import com.examsystem.modules.learning.LearningHistory.Topic;
import com.examsystem.modules.learning.dto.LearningSummary;
import com.examsystem.modules.learning.dto.LearningSummary.Row;
import com.examsystem.modules.learning.dto.LearningSummary.WeakTopic;
import com.examsystem.security.SecurityUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

@Service
class LearningSummaryService {
    private static final int MIN_PEOPLE = 5;
    private static final int TOPIC_LIMIT = 5;

    private final LearningHistory history;
    private final LearningRoster rosters;
    private final ZoneId zone;

    LearningSummaryService(LearningHistory history, LearningRoster rosters,
                           @Value("${exam.display.timezone:Asia/Shanghai}") String timezone) {
        this.history = history;
        this.rosters = rosters;
        this.zone = ZoneId.of(timezone);
    }

    @Scheduled(cron = "0 0 0 1 * *", zone = "${exam.display.timezone:Asia/Shanghai}")
    @Transactional
    public void captureCurrentRoster() {
        rosters.captureIfMissing(YearMonth.now(zone));
    }

    @Transactional
    public LearningSummary summary(String month) {
        SecurityUtils.requireAdmin();
        YearMonth current = YearMonth.now(zone);
        YearMonth period;
        try {
            period = month == null ? current : YearMonth.parse(month);
        } catch (DateTimeParseException invalid) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "请选择有效月份", 422);
        }
        if (period.isAfter(current) || period.getYear() < 1) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "请选择当前月份或过去的月份", 422);
        }
        // Never reconstruct a past month from today's employees.
        if (period.equals(current)) {
            rosters.captureIfMissing(current);
        }
        Map<String, String> roster = rosters.departmentsByEmployee(period);
        Summary practice = new Summary();
        Summary mock = new Summary();
        for (String department : roster.values()) {
            practice.member(department);
            mock.member(department);
        }
        if (!roster.isEmpty()) {
            history.scan(null, period.atDay(1).atStartOfDay(zone).toInstant(),
                    period.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant(), event -> {
                String department = roster.get(event.employee());
                if (department != null) {
                    (event.mock() ? mock : practice).add(department, event);
                }
            });
        }
        return new LearningSummary(period.toString(), current.toString(), MIN_PEOPLE,
                !roster.isEmpty(), practice.rows(), mock.rows());
    }

    private static final class Cell extends AnswerCounts {
        final Set<String> participants = new HashSet<>();
        final Set<String> respondents = new HashSet<>();

        @Override
        void add(Event event) {
            super.add(event);
            participants.add(event.employee());
            if (event.answered()) {
                respondents.add(event.employee());
            }
        }
    }

    private static final class Group {
        int size;
        final Cell total = new Cell();
        final Map<Topic, Cell> topics = new HashMap<>();

        void add(Event event) {
            total.add(event);
            if (event.answered() && event.topic().name() != null) {
                topics.computeIfAbsent(event.topic(), key -> new Cell()).add(event);
            }
        }

        Row aggregate(String label, Set<Cell> hidden) {
            if (hidden.contains(total)) {
                return new Row(label, true, null, null, null);
            }
            double participation = percent(total.participants.size(), size);
            if (total.respondents.size() < MIN_PEOPLE) {
                return new Row(label, false, participation, null, null);
            }
            List<WeakTopic> weakTopics = topics.entrySet().stream()
                    .filter(e -> !hidden.contains(e.getValue()) && e.getValue().ratio() < 1)
                    .sorted(Comparator.<Map.Entry<Topic, Cell>>comparingDouble(e -> e.getValue().ratio())
                            .thenComparing(e -> e.getKey().name()))
                    .limit(TOPIC_LIMIT)
                    .map(e -> new WeakTopic(e.getKey().bankName(), e.getKey().name(),
                            percent(e.getValue().correct, e.getValue().answered))).toList();
            return new Row(label, false, participation, percent(total.correct, total.answered), weakTopics);
        }

        private static double percent(int part, int whole) {
            return Math.round(part * 1000.0 / whole) / 10.0;
        }
    }

    private static final class Summary {
        final Group company = new Group();
        final Map<String, Group> byDepartment = new TreeMap<>();

        void member(String department) {
            company.size++;
            byDepartment.computeIfAbsent(department, key -> new Group()).size++;
        }

        void add(String department, Event event) {
            company.add(event);
            byDepartment.get(department).add(event);
        }

        // A single hidden subgroup can be recovered by subtraction. Suppress a complementary cell too.
        private static void protect(Cell total, List<Cell> parts, Set<Cell> hidden) {
            if (total.participants.size() < MIN_PEOPLE) {
                hidden.add(total);
            }
            int suppressed = 0;
            Cell smallestVisible = null;
            for (Cell cell : parts) {
                int people = cell.participants.size();
                if (people < MIN_PEOPLE || (cell.answered > 0 && cell.respondents.size() < MIN_PEOPLE)) {
                    suppressed += people;
                    hidden.add(cell);
                } else if (smallestVisible == null || people < smallestVisible.participants.size()) {
                    smallestVisible = cell;
                }
            }
            if (suppressed > 0 && suppressed < MIN_PEOPLE && smallestVisible != null) {
                hidden.add(smallestVisible);
            }
        }

        List<Row> rows() {
            Set<Cell> hidden = new HashSet<>();
            protect(company.total, byDepartment.values().stream().map(group -> group.total).toList(), hidden);
            Map<Topic, List<Cell>> breakdown = new HashMap<>();
            byDepartment.values().forEach(group -> group.topics.forEach((topic, cell) ->
                    breakdown.computeIfAbsent(topic, key -> new ArrayList<>()).add(cell)));
            breakdown.forEach((topic, parts) -> protect(company.topics.get(topic), parts, hidden));
            List<Row> rows = new ArrayList<>();
            rows.add(company.aggregate("全企业", hidden));
            byDepartment.forEach((path, group) -> rows.add(group.aggregate(path, hidden)));
            return rows;
        }
    }
}
