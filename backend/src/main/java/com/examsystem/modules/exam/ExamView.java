package com.examsystem.modules.exam;

import com.examsystem.common.JsonHelper;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamRuleLine;
import com.examsystem.modules.exam.repository.ExamPublishedVersionRepository;
import com.examsystem.modules.exam.repository.ExamRuleLineRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
class ExamView {

    private final ExamPublishedVersionRepository publishedVersionRepository;
    private final ExamRuleLineRepository ruleLineRepository;
    private final ExamLifecycleSupport lifecycleSupport;
    private final String portalBaseUrl;

    ExamView(
            ExamPublishedVersionRepository publishedVersionRepository,
            ExamRuleLineRepository ruleLineRepository,
            ExamLifecycleSupport lifecycleSupport,
            @Value("${exam.portal.base-url:http://localhost:5174}") String portalBaseUrl
    ) {
        this.publishedVersionRepository = publishedVersionRepository;
        this.ruleLineRepository = ruleLineRepository;
        this.lifecycleSupport = lifecycleSupport;
        this.portalBaseUrl = portalBaseUrl.endsWith("/")
                ? portalBaseUrl.substring(0, portalBaseUrl.length() - 1)
                : portalBaseUrl;
    }

    boolean hasSnapshot(String versionId) {
        List<ExamRuleLine> lines = ruleLineRepository.findByPublishedVersionIdOrderByLineOrderAsc(versionId);
        return !lines.isEmpty() && lines.stream().allMatch(line -> {
            Map<String, Object> filter = JsonHelper.toMap(line.getFilterJson());
            int count = ExamConfig.stringList(filter.get("candidateVersionIds")).size();
            return line.getDrawCount() > 0 && count >= line.getDrawCount()
                    && (!"all".equals(filter.get("selection")) || count == line.getDrawCount());
        });
    }

    Map<String, Object> examToDto(Exam exam) {
        Instant now = Instant.now();
        String lifecycle = lifecycleSupport.resolveLifecycle(exam, now);
        Map<String, Object> dto = new HashMap<>();
        dto.put("id", exam.getId());
        dto.put("title", exam.getTitle());
        dto.put("description", exam.getDescription());
        dto.put("lifecycle", lifecycle);
        dto.put("runStatus", exam.getRunStatus());
        dto.put("openStartAt", exam.getOpenStartAt());
        dto.put("stopAttemptAt", exam.getStopAttemptAt());
        dto.put("publishedVersionId", exam.getPublishedVersionId());
        dto.put("examCode", exam.getExamCode());
        dto.put("portalUrl", exam.getId() != null ? portalBaseUrl + "/exams/" + exam.getId() : null);
        dto.put("resultLocked", exam.isResultLocked());
        dto.put("resultState", lifecycleSupport.resultState(exam, now));
        dto.put("endBlockReason", "closing".equals(lifecycle) ? lifecycleSupport.wrappingBlockReason(exam, now) : null);
        dto.put("closingRemainingSeconds", lifecycleSupport.closingRemainingSeconds(exam, now));
        attachRuleSummary(dto, exam);
        if (Exam.CANCELLED.equals(lifecycle)) {
            dto.put("employeeVisibleReason", exam.getEmployeeVisibleReason());
        }
        return dto;
    }

    boolean canRevealResult(Map<String, Object> dto, Exam exam, ExamScores.Employee history) {
        return "available".equals(dto.get("resultState")) && Exam.NORMAL.equals(exam.getRunStatus())
                && (!Exam.ENDED.equals(dto.get("lifecycle")) || (exam.getStopAttemptAt() != null && history.activeAttempt() == null));
    }

    void putEligibility(Map<String, Object> dto, Exam exam, ExamScores.Employee history,
                                Map<String, Object> config) {
        String participation = history.participationStatus(String.valueOf(dto.get("lifecycle")));
        dto.put("participationStatus", participation);
        dto.put("participationLabel", participation);
        dto.put("isMakeup", exam.getMakeupOf() != null);
        int remaining = history.remainingAttempts(config);
        dto.put("usedAttempts", history.usedAttempts());
        dto.put("remainingAttempts", remaining);
        if (history.activeAttempt() != null && !Exam.CANCELLED.equals(exam.getLifecycle()) && !exam.isResultLocked()) {
            dto.put("activeAttemptId", history.activeAttempt().getId());
        }
        dto.put("canStartNewAttempt", remaining > 0 && history.activeAttempt() == null
                && Exam.OPEN_FOR_ATTEMPT.equals(dto.get("lifecycle")) && Exam.NORMAL.equals(exam.getRunStatus())
                && !exam.isResultLocked() && hasSnapshot(exam.getPublishedVersionId()));
    }

    private void attachRuleSummary(Map<String, Object> dto, Exam exam) {
        if (exam.getPublishedVersionId() == null) {
            return;
        }
        publishedVersionRepository.findById(exam.getPublishedVersionId()).ifPresent(version -> {
            Map<String, Object> config = JsonHelper.toMap(version.getConfigJson());
            int durationMinutes = ExamConfig.intValue(config.get("durationMinutes"), 60);
            int maxAttempts = ExamConfig.intValue(config.get("maxAttempts"), 1);
            dto.put("durationMinutes", durationMinutes);
            dto.put("maxAttempts", maxAttempts);
            Map<String, Object> ruleSummary = new LinkedHashMap<>();
            ruleSummary.put("durationMinutes", durationMinutes);
            ruleSummary.put("maxAttempts", maxAttempts);
            ruleSummary.put("stopAttemptAt", exam.getStopAttemptAt());
            dto.put("ruleSummary", ruleSummary);
        });
    }
}
