package com.examsystem.modules.exam;

import com.examsystem.common.JsonHelper;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAssignment;
import com.examsystem.modules.exam.entity.ExamAttempt;
import com.examsystem.modules.exam.entity.ExamResult;
import com.examsystem.modules.exam.repository.ExamAssignmentRepository;
import com.examsystem.modules.exam.repository.ExamAttemptRepository;
import com.examsystem.modules.exam.repository.ExamPublishedVersionRepository;
import com.examsystem.modules.exam.repository.ExamResultRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class ExamScores {

    private final ExamAssignmentRepository assignments;
    private final ExamAttemptRepository attempts;
    private final ExamResultRepository results;
    private final ExamPublishedVersionRepository versions;

    public ExamScores(ExamAssignmentRepository assignments, ExamAttemptRepository attempts,
                      ExamResultRepository results, ExamPublishedVersionRepository versions) {
        this.assignments = assignments;
        this.attempts = attempts;
        this.results = results;
        this.versions = versions;
    }

    public BigDecimal passingScore(Exam exam) {
        if (exam.getPublishedVersionId() == null) {
            return null;
        }
        return versions.findById(exam.getPublishedVersionId())
                .map(version -> passingScore(JsonHelper.toMap(version.getConfigJson())))
                .orElse(null);
    }

    public static BigDecimal passingScore(Map<String, Object> config) {
        Object value = config.get("passingScore");
        if (value == null) {
            return null;
        }
        try {
            BigDecimal threshold = new BigDecimal(value.toString().trim());
            return threshold.signum() < 0 ? null : threshold;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static Boolean passed(ExamResult result, BigDecimal threshold) {
        if (result == null || threshold == null) {
            return null;
        }
        return result.getTotalScore().compareTo(threshold) >= 0;
    }

    public static boolean valid(ExamAttempt attempt, ExamResult result) {
        return !attempt.isVoided() && "completed".equals(attempt.getAttemptStatus())
                && result != null && result.isOfficialValid();
    }

    public static Long effectiveSeconds(ExamAttempt attempt) {
        if (attempt == null || attempt.getSubmittedAt() == null) {
            return null;
        }
        long elapsed = Duration.between(attempt.getStartedAt(), attempt.getSubmittedAt()).getSeconds();
        return Math.max(0, elapsed - attempt.getCompensationSeconds());
    }

    public Employee employee(String examId, String employeeId) {
        return employees(examId, List.of(employeeId)).get(employeeId);
    }

    public record Row(ExamAssignment assignment, Employee employee) {}

    public Page<Row> page(Exam exam, PageRequest request) {
        if (exam.getPublishedVersionId() == null) {
            return Page.empty(request);
        }
        Page<ExamAssignment> roster = assignments.findByPublishedVersionIdOrderByEmployeeNoSnapshotAsc(
                exam.getPublishedVersionId(), request);
        Map<String, Employee> people = employees(exam.getId(), roster.map(ExamAssignment::getEmployeeId).getContent());
        return roster.map(assignment -> new Row(assignment, people.get(assignment.getEmployeeId())));
    }

    private Map<String, Employee> employees(String examId, List<String> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        List<ExamAttempt> history = attempts.findByExamIdAndEmployeeIdInOrderByAttemptNumberAsc(examId, ids);
        Map<String, ExamResult> byAttempt = loadResults(history);
        Map<String, Employee> people = new HashMap<>();
        ids.forEach(id -> people.put(id, new Employee()));
        for (ExamAttempt attempt : history) {
            people.get(attempt.getEmployeeId()).accept(attempt, byAttempt.get(attempt.getId()));
        }
        return people;
    }

    public Map<String, ExamResult> loadResults(List<ExamAttempt> history) {
        if (history.isEmpty()) {
            return Map.of();
        }
        Map<String, ExamResult> byAttempt = new HashMap<>();
        for (ExamResult result : results.findByExamAttemptIdIn(history.stream().map(ExamAttempt::getId).toList())) {
            byAttempt.put(result.getExamAttemptId(), result);
        }
        return byAttempt;
    }

    public static final class Employee {
        private final List<ExamAttempt> attempts = new ArrayList<>();
        private final Map<String, ExamResult> results = new HashMap<>();
        private int usedAttempts;
        private int validAttempts;
        private ExamAttempt activeAttempt;
        private ExamAttempt officialAttempt;
        private ExamResult officialResult;

        private void accept(ExamAttempt attempt, ExamResult result) {
            attempts.add(attempt);
            if (result != null) {
                results.put(attempt.getId(), result);
            }
            if (attempt.isVoided() || "voided".equals(attempt.getAttemptStatus())) {
                return;
            }
            usedAttempts++;
            if ("inProgress".equals(attempt.getAttemptStatus()) || "submitting".equals(attempt.getAttemptStatus())) {
                activeAttempt = attempt;
            }
            if (!valid(attempt, result)) {
                return;
            }
            validAttempts++;
            int comparison = officialResult == null ? 1 : result.getTotalScore().compareTo(officialResult.getTotalScore());
            if (comparison > 0 || (comparison == 0 && attempt.getSubmittedAt() != null
                    && (officialAttempt.getSubmittedAt() == null
                    || attempt.getSubmittedAt().isBefore(officialAttempt.getSubmittedAt())))) {
                officialAttempt = attempt;
                officialResult = result;
            }
        }

        public List<ExamAttempt> attempts() { return attempts; }
        public ExamResult result(ExamAttempt attempt) { return results.get(attempt.getId()); }
        public int totalAttempts() { return attempts.size(); }
        public int usedAttempts() { return usedAttempts; }
        public int validAttempts() { return validAttempts; }
        public ExamAttempt latestAttempt() { return attempts.isEmpty() ? null : attempts.get(attempts.size() - 1); }
        public int lastAttemptNumber() { return attempts.isEmpty() ? 0 : latestAttempt().getAttemptNumber(); }
        public ExamAttempt activeAttempt() { return activeAttempt; }
        public ExamAttempt officialAttempt() { return officialAttempt; }
        public ExamResult officialResult() { return officialResult; }
        public Boolean passed(BigDecimal threshold) { return ExamScores.passed(officialResult, threshold); }

        public String participationStatus(String lifecycle) {
            if ("cancelled".equals(lifecycle)) {
                return "已取消";
            }
            if (attempts.isEmpty()) {
                return "ended".equals(lifecycle) ? "缺考" : "未参加";
            }
            if (activeAttempt != null) {
                return "考试中";
            }
            return officialResult == null ? "已参加无有效交卷" : "已交卷";
        }
    }

    public Map<String, Object> summary(Exam exam, String lifecycle) {
        BigDecimal threshold = passingScore(exam);
        int assigned = 0, joined = 0, inProgress = 0, completed = 0, valid = 0, passed = 0, failed = 0, count = 0;
        BigDecimal sum = BigDecimal.ZERO, max = null, min = null;
        boolean ended = "ended".equals(lifecycle);
        boolean cancelled = "cancelled".equals(lifecycle);
        boolean official = !cancelled && !exam.isResultLocked();
        Page<Row> rows;
        int index = 0;
        do {
            rows = page(exam, PageRequest.of(index++, 100));
            for (Row row : rows) {
                Employee employee = row.employee();
                assigned++;
                if (employee.totalAttempts() == 0) {
                    continue;
                }
                joined++;
                count += employee.totalAttempts();
                if (employee.activeAttempt() != null) {
                    inProgress++;
                } else if (employee.officialResult() != null) {
                    completed++;
                }
                // An employee retaking the exam can already have a valid result.
                if (official && employee.officialResult() != null) {
                    valid++;
                    BigDecimal score = employee.officialResult().getTotalScore();
                    sum = sum.add(score);
                    max = max == null ? score : max.max(score);
                    min = min == null ? score : min.min(score);
                    if (threshold != null) {
                        if (employee.passed(threshold)) {
                            passed++;
                        } else {
                            failed++;
                        }
                    }
                }
            }
        } while (rows.hasNext());

        Map<String, Object> participation = Map.of(
                "assignedCount", assigned, "joinedCount", joined,
                "notStartedCount", ended ? 0 : assigned - joined,
                "absentCount", ended ? assigned - joined : 0,
                "inProgressCount", inProgress, "completedCount", completed,
                "voidedCount", joined - inProgress - completed);
        Map<String, Object> metrics = new HashMap<>();
        metrics.put("passedCount", passed);
        metrics.put("failedCount", failed);
        metrics.put("officialValidCount", valid);
        metrics.put("noValidScoreCount", ended && official ? joined - valid : 0);
        metrics.put("passRate", !official || threshold == null || assigned == 0 ? null :
                BigDecimal.valueOf(100L * passed).divide(BigDecimal.valueOf(assigned), 2, RoundingMode.HALF_UP));
        metrics.put("averageScore", valid == 0 ? null : sum.divide(BigDecimal.valueOf(valid), 2, RoundingMode.HALF_UP));
        metrics.put("maxScore", max);
        metrics.put("minScore", min);
        String note = cancelled ? "已取消，仅保留历史，不计入官方统计" : exam.isResultLocked() ? "成绩已锁定，暂停官方统计"
                : threshold == null ? "缺少可靠的发布及格线，需核对后再统计通过情况" : "";
        return Map.of("participation", participation, "results", metrics, "statisticsNote", note, "attemptCount", count);
    }
}
