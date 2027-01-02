package com.examsystem.modules.exam;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.JsonHelper;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAttempt;
import com.examsystem.modules.exam.entity.ExamPaperItem;
import com.examsystem.modules.exam.entity.ExamPublishedVersion;
import com.examsystem.modules.exam.entity.ExamResult;
import com.examsystem.modules.exam.repository.ExamAttemptRepository;
import com.examsystem.modules.exam.repository.ExamPaperItemRepository;
import com.examsystem.modules.exam.repository.ExamPublishedVersionRepository;
import com.examsystem.modules.exam.repository.ExamRepository;
import com.examsystem.modules.question.QuestionService;
import com.examsystem.modules.question.entity.QuestionVersion;
import com.examsystem.security.SecurityUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
public class ExamResultService {

    private final ExamScores examScores;
    private final ExamRepository examRepository;
    private final ExamPublishedVersionRepository publishedVersionRepository;
    private final ExamAttemptRepository attemptRepository;
    private final ExamPaperItemRepository paperItemRepository;
    private final QuestionService questionService;
    private final AuditService auditService;
    private final ExamLifecycleSupport lifecycleSupport;
    private final ExamAccess access;
    private final ExamView examView;

    public ExamResultService(
            ExamScores examScores,
            ExamRepository examRepository,
            ExamPublishedVersionRepository publishedVersionRepository,
            ExamAttemptRepository attemptRepository,
            ExamPaperItemRepository paperItemRepository,
            QuestionService questionService,
            AuditService auditService,
            ExamLifecycleSupport lifecycleSupport,
            ExamAccess access,
            ExamView examView
    ) {
        this.examScores = examScores;
        this.examRepository = examRepository;
        this.publishedVersionRepository = publishedVersionRepository;
        this.attemptRepository = attemptRepository;
        this.paperItemRepository = paperItemRepository;
        this.questionService = questionService;
        this.auditService = auditService;
        this.lifecycleSupport = lifecycleSupport;
        this.access = access;
        this.examView = examView;
    }

    @Transactional
    public Map<String, Object> getAttemptResult(String attemptId) {
        // Keep cancellation, outage locks and voiding ordered with first disclosure.
        Exam exam = examRepository.findForReview(attemptId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "尝试不存在", 404));
        ExamAttempt attempt = access.lockAttempt(attemptId);
        SecurityUtils.requireOwner(attempt.getEmployeeId());
        ExamScores.Employee history = examScores.employee(exam.getId(), attempt.getEmployeeId());
        ExamPublishedVersion version = publishedVersionRepository.findById(attempt.getPublishedVersionId()).orElse(null);
        Map<String, Object> dto = attemptSummaryToDto(attempt, exam, version, history, Instant.now(), true);
        switch (String.valueOf(dto.get("resultState"))) {
            case "locked" -> dto.put("neutralMessage", "结果锁定，异常处理中，请等待企业通知");
            case "closing" -> dto.put("neutralMessage", "考试正在收尾，正在确认平台运行状态");
            case Exam.CANCELLED -> dto.put("cancelNotice",
                    exam.getEmployeeVisibleReason() != null && !exam.getEmployeeVisibleReason().isBlank()
                            ? exam.getEmployeeVisibleReason() : "考试已取消");
        }
        return dto;
    }

    private void putVisibleScore(Map<String, Object> dto, ExamAttempt attempt, ExamScores.Employee history,
                                 Map<String, Object> visibility, BigDecimal passingScore) {
        ExamResult result = history.result(attempt);
        if (!ExamScores.valid(attempt, result) || !ExamResultVisibility.flag(visibility, "summaryVisible")) {
            return;
        }
        if (ExamResultVisibility.flag(visibility, "showScore")) {
            dto.put("totalScore", result.getTotalScore());
            dto.put("maxScore", result.getMaxScore());
            if (history.officialAttempt() != null) {
                dto.put("isOfficialAttempt", attempt.getId().equals(history.officialAttempt().getId()));
            }
        }
        if (passingScore != null && ExamResultVisibility.flag(visibility, "passConclusionVisible")) {
            dto.put("passed", result.getTotalScore().compareTo(passingScore) >= 0);
        }
        if (passingScore != null && ExamResultVisibility.flag(visibility, "passingScoreVisible")) {
            dto.put("passingScore", passingScore);
        }
    }

    private void putResultDetails(Map<String, Object> dto, ExamResult result,
                                  Map<String, Object> visibility, boolean includeItems) {
        if (result == null || !ExamResultVisibility.flag(visibility, "summaryVisible")) return;
        boolean review = includeItems && ExamResultVisibility.flag(visibility, "perItemReviewAllowed");
        if (!review && !ExamResultVisibility.flag(visibility, "showCorrectCount")
                && !ExamResultVisibility.flag(visibility, "showWrongCount")) return;
        Map<String, ExamPaperItem> paperById = new HashMap<>();
        Map<String, QuestionVersion> versions = Map.of();
        if (review) {
            List<ExamPaperItem> paper = paperItemRepository.findByExamAttemptIdOrderByItemOrderAsc(result.getExamAttemptId());
            versions = questionService.requireVersions(
                    paper.stream().map(ExamPaperItem::getQuestionVersionId).collect(Collectors.toSet()));
            for (ExamPaperItem item : paper) paperById.put(item.getId(), item);
        }
        Object parsed = JsonHelper.parse(result.getDetailJson());
        int correct = 0;
        int wrong = 0;
        List<Map<String, Object>> items = new ArrayList<>();
        List<?> details = parsed instanceof List<?> list ? list : List.of();
        for (Object item : details) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            if (Boolean.TRUE.equals(map.get("isCorrect"))) {
                correct++;
            } else if (map.get("userAnswer") instanceof List<?> answers && !answers.isEmpty()) {
                wrong++;
            }
            if (review) {
                items.add(visibleItem(map, paperById.get(map.get("itemId")), versions, visibility));
            }
        }
        if (ExamResultVisibility.flag(visibility, "showCorrectCount")) {
            dto.put("correctCount", correct);
        }
        if (ExamResultVisibility.flag(visibility, "showWrongCount")) {
            dto.put("wrongCount", wrong);
        }
        if (review) {
            dto.put("items", items);
        }
    }

    // Build from the fields the policy permits. Historical detail JSON also contains hidden answers.
    private Map<String, Object> visibleItem(Map<?, ?> map, ExamPaperItem paperItem,
                                            Map<String, QuestionVersion> versions, Map<String, Object> visibility) {
        Map<String, Object> copy = new LinkedHashMap<>();
        copy.put("itemId", map.get("itemId"));
        var question = paperItem == null ? null : versions.get(paperItem.getQuestionVersionId());
        if (question != null) {
            copy.put("stem", question.getStem());
            copy.put("type", question.getType());
        }
        if (ExamResultVisibility.flag(visibility, "showAnswers")) {
            if (question != null) {
                copy.put("options", JsonHelper.toMapList(question.getOptionsJson()));
                copy.put("score", paperItem.getScore());
            }
            if (ExamResultVisibility.flag(visibility, "showScore") && map.get("score") != null) {
                copy.put("earnedScore", map.get("score"));
            }
            copy.put("userAnswer", map.get("userAnswer"));
            copy.put("standardAnswer", map.get("standardAnswer"));
            copy.put("isCorrect", map.get("isCorrect"));
        }
        if (ExamResultVisibility.flag(visibility, "showExplanation")) {
            copy.put("explanation", map.get("explanation"));
        }
        return copy;
    }

    private Map<String, Object> attemptFacts(ExamAttempt attempt, String lifecycle) {
        Map<String, Object> dto = new HashMap<>();
        dto.put("attemptId", attempt.getId());
        dto.put("examId", attempt.getExamId());
        dto.put("attemptStatus", attempt.getAttemptStatus());
        dto.put("attemptNumber", attempt.getAttemptNumber());
        dto.put("startedAt", attempt.getStartedAt());
        dto.put("submittedAt", attempt.getSubmittedAt());
        dto.put("submitted", attempt.getSubmittedAt() != null);
        dto.put("voided", attempt.isVoided());
        if (attempt.isVoided() && !Exam.CANCELLED.equals(lifecycle)) {
            dto.put("employeeVisibleReason", attempt.getEmployeeVisibleReason());
        }
        return dto;
    }

    Map<String, Object> attemptSummaryToDto(
            ExamAttempt attempt,
            Exam exam,
            ExamPublishedVersion version,
            ExamScores.Employee history,
            Instant now,
            boolean includeItems
    ) {
        String lifecycle = exam == null ? null : lifecycleSupport.resolveLifecycle(exam, now);
        Map<String, Object> dto = attemptFacts(attempt, lifecycle);
        if (exam == null) {
            return dto;
        }
        String resultState = lifecycleSupport.resultState(exam, now);
        dto.put("examTitle", exam.getTitle());
        dto.put("examCode", exam.getExamCode());
        dto.put("lifecycle", lifecycle);
        dto.put("runStatus", exam.getRunStatus());
        dto.put("resultLocked", exam.isResultLocked());
        dto.put("resultState", resultState);
        if (Exam.CANCELLED.equals(lifecycle)) {
            dto.put("employeeVisibleReason", exam.getEmployeeVisibleReason());
        }
        Map<String, Object> versionConfig = version != null ? JsonHelper.toMap(version.getConfigJson()) : Map.of();
        examView.putEligibility(dto, exam, history, versionConfig);
        ExamResult result = history.result(attempt);
        boolean available = version != null && version.getId().equals(exam.getPublishedVersionId())
                && examView.canRevealResult(dto, exam, history);
        var policy = ExamConfig.section(versionConfig, "resultPolicy");
        var passingScore = ExamScores.passingScore(versionConfig);
        var examVisibility = ExamResultVisibility.flags(policy, available, lifecycle);
        var visibility = ExamScores.valid(attempt, result) ? examVisibility
                : ExamResultVisibility.flags(policy, false, lifecycle);
        dto.put("visibility", visibility);
        putVisibleScore(dto, attempt, history, visibility, passingScore);
        putResultDetails(dto, result, visibility, includeItems);
        if (includeItems) {
            // Only the selected attempt may disclose a paper or create a disclosure audit.
            dto.put("attempts", history.attempts().stream().map(other -> {
                var row = attemptFacts(other, lifecycle);
                if (Objects.equals(other.getPublishedVersionId(), exam.getPublishedVersionId())) {
                    putVisibleScore(row, other, history, examVisibility, passingScore);
                }
                return row;
            }).toList());
        }
        if (dto.get("items") instanceof List<?> items && !items.isEmpty() && attempt.getReviewDisclosedAt() == null
                && attempt.getEmployeeId().equals(SecurityUtils.getCurrentEmployeeId())
                && attemptRepository.markReviewDisclosed(attempt.getId(), now) == 1) {
            auditService.log("attempt.review.disclose", "ExamAttempt", attempt.getId(), null,
                    Map.of("examId", exam.getId(), "disclosedSolutions", visibility.get("showAnswers"),
                            "explanation", visibility.get("showExplanation")), null);
        }
        return dto;
    }
}
