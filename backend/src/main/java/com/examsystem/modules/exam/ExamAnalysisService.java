package com.examsystem.modules.exam;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.JsonHelper;
import com.examsystem.modules.exam.repository.ExamRepository;
import com.examsystem.modules.question.entity.QuestionVersion;
import com.examsystem.modules.question.repository.QuestionVersionRepository;
import com.examsystem.security.SecurityUtils;
import jakarta.persistence.EntityManager;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

@Service
public class ExamAnalysisService {
    private final ExamRepository exams;
    private final ExamScores scores;
    private final QuestionVersionRepository versions;
    private final EntityManager entityManager;
    private final ExamLifecycleSupport lifecycle;

    public ExamAnalysisService(ExamRepository exams, ExamScores scores, QuestionVersionRepository versions,
                               EntityManager entityManager, ExamLifecycleSupport lifecycle) {
        this.exams = exams;
        this.scores = scores;
        this.versions = versions;
        this.entityManager = entityManager;
        this.lifecycle = lifecycle;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> analyze(String id) {
        SecurityUtils.requireAdmin();
        var exam = exams.findById(id).orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "考试不存在", 404));
        if (exam.isResultLocked() || "cancelled".equals(exam.getLifecycle())) {
            throw BusinessException.of(ErrorCode.REP_RESULT_LOCKED, "结果锁定或已取消，无法分析", 409);
        }
        if (!"ended".equals(lifecycle.resolveLifecycle(exam))) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "请等待考试结束后再查看分析", 409);
        }
        BigDecimal threshold = scores.passingScore(exam);
        if (threshold == null) throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "缺少已发布的考试规则", 422);

        Map<String, DepartmentStats> departments = new TreeMap<>();
        Map<String, QuestionStats> questions = new TreeMap<>();
        boolean incomplete = false;
        // Use exactly the same selected attempts as the two-sheet official export.
        Page<ExamScores.Row> page;
        int index = 0;
        do {
            page = scores.page(exam, PageRequest.of(index++, 40));
            var answers = new ArrayList<Answer>();
            var unseen = new LinkedHashSet<String>();
            for (ExamScores.Row row : page) {
                var department = departments.computeIfAbsent(row.assignment().getDepartmentPathSnapshot(), k -> new DepartmentStats());
                department.assigned++;
                if (Boolean.TRUE.equals(row.employee().passed(threshold))) department.passed++;
                var result = row.employee().officialResult();
                if (result == null) continue;
                var items = JsonHelper.toMapList(result.getDetailJson());
                if (items.isEmpty()) incomplete = true;
                for (var item : items) {
                    if (!(item.get("questionVersionId") instanceof String version)
                            || !(item.get("userAnswer") instanceof List<?> answer)
                            || !(item.get("isCorrect") instanceof Boolean correct)) {
                        incomplete = true;
                        continue;
                    }
                    answers.add(new Answer(version, answer, correct));
                    if (!questions.containsKey(version)) unseen.add(version);
                }
            }
            var ids = new ArrayList<>(unseen);
            for (int from = 0; from < ids.size(); from += 500) {
                for (var version : versions.findAllById(ids.subList(from, Math.min(ids.size(), from + 500)))) {
                    questions.put(version.getId(), new QuestionStats(version));
                }
            }
            for (var answer : answers) {
                QuestionStats question = questions.get(answer.version());
                if (question == null) incomplete = true;
                else question.record(answer);
            }
            entityManager.clear();
        } while (page.hasNext());

        Map<String, Counts> points = new LinkedHashMap<>();
        for (var question : questions.values()) {
            var group = points.computeIfAbsent(question.point, k -> new Counts());
            group.label = question.label;
            group.correct += question.correct;
            group.wrong += question.wrong;
            group.blank += question.blank;
        }
        return Map.of("departments", departments.entrySet().stream().map(e -> Map.of(
                        "departmentPath", e.getKey(), "assignedCount", e.getValue().assigned,
                        "passedCount", e.getValue().passed, "passRate", percent(e.getValue().passed, e.getValue().assigned))).toList(),
                "questions", questions.values().stream().map(QuestionStats::summary).toList(),
                "knowledgePoints", points.values().stream().map(Counts::summary).toList(),
                "incomplete", incomplete);
    }

    private static BigDecimal percent(int value, int total) {
        return total == 0 ? null : BigDecimal.valueOf(value * 100L).divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP);
    }

    private static class DepartmentStats {
        int assigned, passed;
    }

    private static class Counts {
        int correct, wrong, blank;
        String label;

        Map<String, Object> summary() {
            var row = new LinkedHashMap<String, Object>();
            row.put("knowledgePoint", label);
            row.put("drawn", correct + wrong + blank);
            row.put("correct", correct);
            row.put("wrong", wrong);
            row.put("unanswered", blank);
            row.put("accuracy", percent(correct, correct + wrong));
            return row;
        }
    }

    private record Answer(String version, List<?> answer, boolean correct) {}

    private static class OptionStats {
        final String key, text;
        final boolean correct;
        int count;

        OptionStats(String key, String text, boolean correct) {
            this.key = key;
            this.text = text;
            this.correct = correct;
        }

        Map<String, Object> summary(int answered) {
            var row = new LinkedHashMap<String, Object>();
            row.put("key", key);
            row.put("text", text);
            row.put("correct", correct);
            row.put("count", count);
            row.put("rate", percent(count, answered));
            return row;
        }
    }

    private static final class QuestionStats extends Counts {
        final String id, stem, point;
        final int versionNo;
        final Map<String, OptionStats> options = new LinkedHashMap<>();

        QuestionStats(QuestionVersion version) {
            id = version.getId();
            stem = version.getStem();
            versionNo = version.getVersionNo();
            label = Objects.requireNonNullElse(version.getKnowledgePointNameSnapshot(),
                    Objects.requireNonNullElse(version.getCategoryNameSnapshot(), "未归类"));
            point = version.getKnowledgePointIdSnapshot() == null ? "category:" + version.getCategoryIdSnapshot()
                    : "point:" + version.getKnowledgePointIdSnapshot();
            if ("essay".equals(version.getType())) return;
            var answerKeys = JsonHelper.toStringList(version.getStandardAnswer());
            for (var option : JsonHelper.toMapList(version.getOptionsJson())) {
                if (option.get("key") instanceof String key) {
                    options.put(key, new OptionStats(key, Objects.toString(option.get("text"), ""), answerKeys.contains(key)));
                }
            }
        }

        void record(Answer item) {
            if (item.answer().isEmpty()) blank++;
            else if (item.correct()) correct++;
            else wrong++;
            // Only frozen option keys can affect statistics. Never group user-supplied text.
            if (options.isEmpty()) return;
            item.answer().stream().filter(String.class::isInstance).map(String.class::cast)
                    .map(String::trim).distinct().map(options::get).filter(Objects::nonNull).forEach(o -> o.count++);
        }

        @Override Map<String, Object> summary() {
            var row = super.summary();
            row.put("stem", stem);
            row.put("versionId", id);
            row.put("versionNo", versionNo);
            row.put("options", options.values().stream().map(o -> o.summary(correct + wrong)).toList());
            return row;
        }
    }
}
