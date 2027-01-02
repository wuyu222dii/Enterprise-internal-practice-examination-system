package com.examsystem.modules.exam;

import com.examsystem.modules.exam.entity.Exam;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Component
class ExamPublicationValidator {

    private static final int MAX_ASSIGNEES = 2000;

    private final ExamMakeupService makeup;
    private final ExamLifecycleSupport lifecycleSupport;

    ExamPublicationValidator(
            ExamMakeupService makeup,
            ExamLifecycleSupport lifecycleSupport
    ) {
        this.makeup = makeup;
        this.lifecycleSupport = lifecycleSupport;
    }

    Map<String, Object> validatePublication(Exam exam, Map<String, Object> config,
            List<Map<String, Object>> ruleLines, int assigneeCount, List<Map<String, Object>> issues) {
        if (exam.getTitle() == null || exam.getTitle().isBlank() || "未命名考试".equals(exam.getTitle())) {
            issues.add(issue("EXM_MISSING_TITLE", "缺少考试标题"));
        }
        if (exam.getOpenStartAt() == null || exam.getStopAttemptAt() == null
                || !exam.getStopAttemptAt().isAfter(exam.getOpenStartAt())
                || !exam.getStopAttemptAt().isAfter(Instant.now())) {
            issues.add(issue("EXM_MISSING_OPEN_WINDOW", "停止新开卷时间必须晚于开放开始时间和当前时间"));
        }
        if (lifecycleSupport.hasPlatformOutage()) {
            issues.add(issue("ATT_EXAM_PAUSED", "平台故障处理中，请恢复后重新预检"));
        }
        Map<String, Object> policy = ExamConfig.section(config, "resultPolicy");
        if (!List.of("afterSubmit", "afterExamEnd").contains(String.valueOf(policy.getOrDefault("revealTiming", "afterSubmit")))) {
            issues.add(issue("EXM_INVALID_VISIBILITY", "请检查成绩公开时间"));
        }
        Map<String, Object> rules = ExamConfig.section(config, "rules");
        int duration = ExamConfig.intValue(rules.get("durationMinutes"), 0);
        int attempts = ExamConfig.intValue(rules.get("maxAttempts"), 0);
        if (duration < 1 || duration > 480 || attempts < 1 || attempts > 10) {
            issues.add(issue("EXM_INVALID_LIMITS", "时长须为 1 至 480 分钟，次数须为 1 至 10 次"));
        }
        PaperTotals totals = validateRules(ruleLines, issues);
        int totalQuestions = totals.questions();
        BigDecimal totalScore = totals.score();
        BigDecimal passingScore = ExamScores.passingScore(rules);
        if (exam.getMakeupOf() != null) makeup.validateScores(exam.getMakeupOf(), totalScore, passingScore, issues);
        if (passingScore == null || passingScore.signum() < 0 || passingScore.compareTo(totalScore) > 0) {
            issues.add(issue("EXM_INVALID_PASSING_SCORE", "及格分必须在 0 和试卷总分之间"));
        }

        if (assigneeCount == 0 || assigneeCount > MAX_ASSIGNEES) {
            issues.add(issue("EXM_INVALID_ASSIGNMENTS", "应考人数须为 1 至 2000 名在职员工"));
        }
        boolean ready = issues.isEmpty();
        Map<String, Object> result = new HashMap<>();
        result.put("examId", exam.getId());
        result.put("ready", ready);
        result.put("passed", ready);
        result.put("issues", issues);
        result.put("totalQuestions", totalQuestions);
        result.put("totalScore", totalScore);
        result.put("assigneeCount", assigneeCount);
        return result;
    }

    Map<String, Object> issue(String code, String message) {
        Map<String, Object> issue = new LinkedHashMap<>();
        issue.put("code", code);
        issue.put("message", message);
        return issue;
    }

    private Map<String, Object> issue(String code, String message, int ruleLineIndex) {
        Map<String, Object> issue = issue(code, message);
        issue.put("ruleLineIndex", ruleLineIndex);
        return issue;
    }

    private record PaperTotals(int questions, BigDecimal score) {
    }

    private PaperTotals validateRules(List<Map<String, Object>> ruleLines, List<Map<String, Object>> issues) {
        if (ruleLines.isEmpty() || ruleLines.size() > 50) {
            issues.add(issue("EXM_MISSING_RULES", "请配置 1 至 50 条组卷规则"));
        }

        if (ruleLines.stream().map(line -> line.get("bankId")).distinct().count() > 10) {
            issues.add(issue("EXM_TOO_MANY_BANKS", "单场考试最多引用 10 个题库"));
        }
        int totalQuestions = 0;
        BigDecimal totalScore = BigDecimal.ZERO;
        Map<String, Integer> owners = new HashMap<>();
        for (int i = 0; i < ruleLines.size(); i++) {
            Map<String, Object> line = ruleLines.get(i);
            if (!Objects.toString(line.get("knowledgePointId"), "").isBlank()
                    && Objects.toString(line.get("categoryId"), "").isBlank()) {
                issues.add(issue("EXM_MISSING_CATEGORY", "指定知识点时须同时选择分类", i));
            }
            int count = ExamConfig.intValue(line.get("drawCount"), 0);
            BigDecimal score = ExamConfig.decimalValue(line.get("scorePerQuestion"), BigDecimal.ZERO);
            if (count < 1 || count > 100 || score.signum() <= 0 || score.stripTrailingZeros().scale() > 2) {
                issues.add(issue("EXM_INVALID_DRAW_COUNT", "请检查抽题数量和单题分值（正数，最多两位小数）", i));
                continue;
            }
            totalQuestions += count;
            totalScore = totalScore.add(score.multiply(BigDecimal.valueOf(count)));
            List<String> pool = ExamConfig.stringList(line.get("candidateVersionIds"));
            if (pool.size() < count) {
                Map<String, Object> shortage = issue("EXM_INSUFFICIENT_POOL", "规则行 " + (i + 1) + " 题池不足", i);
                shortage.put("required", count);
                shortage.put("available", pool.size());
                shortage.put("shortage", count - pool.size());
                issues.add(shortage);
            }
            Set<Integer> overlaps = new LinkedHashSet<>();
            for (String version : pool) {
                Integer previous = owners.putIfAbsent(version, i);
                if (previous != null) overlaps.add(previous);
            }
            for (int previous : overlaps) {
                Map<String, Object> overlap = issue("EXM_OVERLAPPING_RULES",
                        "规则行 " + (previous + 1) + " 与 " + (i + 1) + " 候选题集重叠", previous);
                overlap.put("otherLineIndex", i);
                issues.add(overlap);
            }
        }
        if (owners.size() > 50000) {
            issues.add(issue("EXM_POOL_TOO_LARGE", "单场候选题不能超过 50000 道"));
        }
        if (totalQuestions > 100) {
            issues.add(issue("EXM_PAPER_TOO_LARGE", "单场试卷不得超过 100 题"));
        }
        return new PaperTotals(totalQuestions, totalScore);
    }
}
