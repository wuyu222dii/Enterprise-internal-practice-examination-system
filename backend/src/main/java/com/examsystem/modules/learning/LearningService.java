package com.examsystem.modules.learning;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.modules.learning.LearningHistory.Event;
import com.examsystem.modules.learning.LearningHistory.Topic;
import com.examsystem.modules.organization.repository.DepartmentRepository;
import com.examsystem.modules.practice.repository.PracticeSessionItemRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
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
import java.util.stream.IntStream;

@Service
public class LearningService {
    private static final int MIN_PEOPLE = 5;
    private final JdbcTemplate jdbc;
    private final LearningHistory history;
    private final DepartmentRepository departments;
    private final PracticeSessionItemRepository items;
    private final ZoneId zone;

    LearningService(JdbcTemplate jdbc, LearningHistory history, DepartmentRepository departments,
                    PracticeSessionItemRepository items, @Value("${exam.display.timezone:Asia/Shanghai}") String timezone) {
        this.jdbc = jdbc;
        this.history = history;
        this.departments = departments;
        this.items = items;
        this.zone = ZoneId.of(timezone);
    }

    private static class Counts {
        int answered, correct, unanswered;
        void add(Event event) {
            if (!event.answered()) unanswered++;
            else {
                answered++;
                if (event.correct()) correct++;
            }
        }
        double ratio() { return answered == 0 ? 1 : (double) correct / answered; }
        Map<String, Integer> data() {
            return Map.of("answered", answered, "correct", correct, "unanswered", unanswered);
        }
    }

    private static final class Pair {
        final Counts practice = new Counts();
        final Counts mock = new Counts();
        void add(Event event) { (event.mock() ? mock : practice).add(event); }
        Map<String, Object> data(LocalDate day) {
            return Map.of("date", day, "practice", practice.data(), "mock", mock.data());
        }
    }

    private record Breakdown(Topic topic, boolean mock) {}
    private record Scope(String bank, String category, String point) {}

    @Transactional(readOnly = true)
    public Map<String, Object> personal(String employeeId) {
        SecurityUtils.requireOwner(employeeId);
        Instant now = Instant.now();
        LocalDate today = now.atZone(zone).toLocalDate();
        Map<LocalDate, Pair> recent = new TreeMap<>();
        IntStream.range(0, 30).forEach(offset -> recent.put(today.minusDays(offset), new Pair()));
        Pair all = new Pair();
        Set<LocalDate> days = new HashSet<>();
        Map<Breakdown, Counts> topics = new HashMap<>();
        history.scan(employeeId, Instant.EPOCH, now, event -> {
            LocalDate day = event.at().atZone(zone).toLocalDate();
            days.add(day);
            all.add(event);
            Pair daily = recent.get(day);
            if (daily == null) return;
            daily.add(event);
            if (event.topic().categoryId() != null && event.topic().name() != null) {
                topics.computeIfAbsent(new Breakdown(event.topic(), event.mock()), key -> new Counts()).add(event);
            }
        });

        var scores = jdbc.query("""
                select b.name, r.created_at, r.total_score, r.max_score
                from mock_results r join mock_attempts m on m.id = r.mock_attempt_id
                join question_banks b on b.id = m.question_bank_id
                where m.employee_id = ? and m.status = 'completed'
                order by r.created_at desc, r.id desc limit 10
                """, (rs, n) -> Map.of("date", rs.getTimestamp(2).toInstant().atZone(zone).toLocalDate(),
                "bankName", rs.getString(1), "score", rs.getBigDecimal(3), "max", rs.getBigDecimal(4)), employeeId);
        return Map.of("days", days.size(), "practice", all.practice.data(), "mock", all.mock.data(),
                "daily", recent.entrySet().stream().map(e -> e.getValue().data(e.getKey())).toList(),
                "scores", scores, "recommendations", recommendations(topics), "reviews", reviews(employeeId, now));
    }

    private List<Map<String, Object>> recommendations(Map<Breakdown, Counts> topics) {
        var ranked = topics.entrySet().stream()
                .filter(e -> e.getValue().answered >= 3 && e.getValue().correct < e.getValue().answered)
                .sorted(Comparator.<Map.Entry<Breakdown, Counts>>comparingDouble(e -> e.getValue().ratio())
                        .thenComparingInt(e -> -e.getValue().answered).thenComparing(e -> e.getKey().topic().name()))
                .limit(6).toList();
        Map<Scope, Integer> available = new HashMap<>();
        ranked.stream().map(e -> e.getKey().topic().bank()).distinct().forEach(bank -> {
            for (var candidate : items.candidates(bank)) {
                available.merge(new Scope(bank, candidate.getCategoryId(), null), 1, Integer::sum);
                if (candidate.getKnowledgePointId() != null) {
                    available.merge(new Scope(bank, candidate.getCategoryId(), candidate.getKnowledgePointId()), 1, Integer::sum);
                }
            }
        });
        List<Map<String, Object>> result = new ArrayList<>();
        for (var entry : ranked) {
            Topic t = entry.getKey().topic();
            var row = new HashMap<String, Object>(entry.getValue().data());
            row.put("source", entry.getKey().mock() ? "mock" : "practice");
            row.put("questionBankId", t.bank());
            row.put("bankName", t.bankName());
            row.put("categoryId", t.categoryId());
            row.put("knowledgePointId", t.pointId());
            row.put("name", t.name());
            row.put("availableCount", available.getOrDefault(new Scope(t.bank(), t.categoryId(), t.pointId()), 0));
            result.add(row);
        }
        return result;
    }

    private List<Map<String, Object>> reviews(String employee, Instant now) {
        return jdbc.query("""
                select b.id, b.name, min(w.review_due_at), sum(case when w.review_due_at <= ? then 1 else 0 end)
                from wrong_book_entries w join questions q on q.id = w.question_id
                join question_banks b on b.id = q.question_bank_id
                join question_versions v on v.question_id = q.id
                where w.employee_id = ? and w.status = 'cleared' and w.review_due_at is not null
                  and q.status = 'active' and b.status = 'active' and b.practice_enabled
                  and v.status = 'active' and v.version_no = (select max(x.version_no) from question_versions x where x.question_id=q.id)
                group by b.id, b.name order by min(w.review_due_at), b.id
                """, (row, n) -> Map.of("questionBankId", row.getString(1), "bankName", row.getString(2),
                "dueAt", row.getTimestamp(3).toInstant(), "dueCount", row.getInt(4)), java.sql.Timestamp.from(now), employee);
    }

    // Only the server chooses a roster. Old months are never reconstructed from today's employees.
    @Scheduled(cron = "0 0 0 1 * *", zone = "${exam.display.timezone:Asia/Shanghai}")
    @Transactional
    public void captureCurrentRoster() {
        String month = YearMonth.now(zone).toString();
        if (hasRoster(month)) return;
        departments.lockOrganization();
        if (!hasRoster(month)) {
            jdbc.update("""
                    insert into learning_roster (report_month, employee_id, department_path)
                    select ?, e.id, d.path from employees e join departments d on d.id=e.department_id
                    where e.status='active' and d.status='active'
                    """, month);
        }
    }

    private boolean hasRoster(String month) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists(select 1 from learning_roster where report_month=?)", Boolean.class, month));
    }

    private static final class Cell extends Counts {
        final Set<String> participants = new HashSet<>();
        final Set<String> respondents = new HashSet<>();
        @Override void add(Event event) {
            super.add(event);
            participants.add(event.employee());
            if (event.answered()) respondents.add(event.employee());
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

        Map<String, Object> aggregate(String label, Set<Cell> hidden) {
            Map<String, Object> result = new HashMap<>();
            result.put("label", label);
            boolean suppress = hidden.contains(total);
            result.put("suppressed", suppress);
            if (suppress) return result;
            result.put("participation", percent(total.participants.size(), size));
            if (total.respondents.size() >= MIN_PEOPLE) {
                result.put("accuracy", percent(total.correct, total.answered));
                result.put("weakTopics", topics.entrySet().stream()
                        .filter(e -> !hidden.contains(e.getValue()) && e.getValue().ratio() < 1)
                        .sorted(Comparator.<Map.Entry<Topic, Cell>>comparingDouble(e -> e.getValue().ratio())
                                .thenComparing(e -> e.getKey().name()))
                        .limit(5)
                        .map(e -> Map.of("bankName", e.getKey().bankName(), "name", e.getKey().name(),
                                "accuracy", percent(e.getValue().correct, e.getValue().answered))).toList());
            }
            return result;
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
            if (total.participants.size() < MIN_PEOPLE) hidden.add(total);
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
            if (suppressed > 0 && suppressed < MIN_PEOPLE && smallestVisible != null) hidden.add(smallestVisible);
        }

        List<Map<String, Object>> rows() {
            Set<Cell> hidden = new HashSet<>();
            protect(company.total, byDepartment.values().stream().map(group -> group.total).toList(), hidden);
            Map<Topic, List<Cell>> breakdown = new HashMap<>();
            byDepartment.values().forEach(group -> group.topics.forEach((topic, cell) ->
                    breakdown.computeIfAbsent(topic, key -> new ArrayList<>()).add(cell)));
            breakdown.forEach((topic, parts) -> protect(company.topics.get(topic), parts, hidden));
            List<Map<String, Object>> rows = new ArrayList<>();
            rows.add(company.aggregate("全企业", hidden));
            byDepartment.forEach((path, group) -> rows.add(group.aggregate(path, hidden)));
            return rows;
        }
    }

    @Transactional
    public Map<String, Object> summary(String month) {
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
        if (period.equals(current)) captureCurrentRoster();
        Map<String, String> roster = new HashMap<>();
        var practice = new Summary();
        var mock = new Summary();
        jdbc.query("select employee_id, department_path from learning_roster where report_month=?", row -> {
            String department = row.getString(2);
            roster.put(row.getString(1), department);
            practice.member(department);
            mock.member(department);
        }, period.toString());
        if (!roster.isEmpty()) {
            history.scan(null, period.atDay(1).atStartOfDay(zone).toInstant(),
                    period.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant(), event -> {
                String department = roster.get(event.employee());
                if (department != null) (event.mock() ? mock : practice).add(department, event);
            });
        }
        return Map.of("month", period.toString(), "currentMonth", current.toString(),
                "minPeople", MIN_PEOPLE, "hasRoster", !roster.isEmpty(),
                "practice", practice.rows(), "mock", mock.rows());
    }
}
