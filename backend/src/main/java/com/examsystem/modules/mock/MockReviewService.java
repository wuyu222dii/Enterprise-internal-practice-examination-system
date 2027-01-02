package com.examsystem.modules.mock;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.JsonHelper;
import com.examsystem.common.PageDto;
import com.examsystem.modules.mock.MockPaperReader.AnsweredItem;
import com.examsystem.modules.mock.dto.MockAttemptSummary;
import com.examsystem.modules.mock.entity.MockAttempt;
import com.examsystem.modules.mock.entity.MockPaperItem;
import com.examsystem.modules.mock.entity.MockResult;
import com.examsystem.modules.mock.repository.MockAttemptRepository;
import com.examsystem.modules.mock.repository.MockResultRepository;
import com.examsystem.modules.question.entity.QuestionVersion;
import com.examsystem.modules.scoring.ScoringService;
import com.examsystem.security.SecurityUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
class MockReviewService {
    private final MockAttemptRepository attemptRepository;
    private final MockResultRepository resultRepository;
    private final MockSubmissionService submissions;
    private final MockPaperReader papers;
    private final ScoringService scoringService;

    MockReviewService(
            MockAttemptRepository attemptRepository,
            MockResultRepository resultRepository,
            MockSubmissionService submissions,
            MockPaperReader papers,
            ScoringService scoringService
    ) {
        this.attemptRepository = attemptRepository;
        this.resultRepository = resultRepository;
        this.submissions = submissions;
        this.papers = papers;
        this.scoringService = scoringService;
    }

    @Transactional
    public Map<String, Object> getResult(String attemptId) {
        MockAttempt attempt = submissions.lockOwnedAttempt(attemptId);
        submissions.finishIfExpired(attempt);
        Map<String, Object> dto = new HashMap<>();
        dto.put("attemptId", attemptId);
        dto.put("status", attempt.getStatus());
        if (MockAttempt.TERMINATED.equals(attempt.getStatus())) {
            dto.put("abandoned", true);
            dto.put("terminatedAt", attempt.getTerminatedAt());
            dto.put("items", buildReviewItems(attempt.getId(), null));
            return dto;
        }
        MockResult result = resultRepository.findByMockAttemptId(attemptId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "结果不存在", 404));
        dto.put("totalScore", result.getTotalScore());
        dto.put("maxScore", result.getMaxScore());
        List<Map<String, Object>> detail = JsonHelper.toMapList(result.getDetailJson());
        dto.put("detail", detail);
        Map<String, Boolean> marks = new HashMap<>();
        for (var row : detail) {
            marks.put((String) row.get("itemId"), (Boolean) row.get("isCorrect"));
        }
        List<Map<String, Object>> review = buildReviewItems(attempt.getId(), marks);
        dto.put("items", review);
        dto.put("correctCount", review.stream().filter(item -> Boolean.TRUE.equals(item.get("isCorrect"))).count());
        dto.put("wrongCount", review.stream().filter(item -> Boolean.FALSE.equals(item.get("isCorrect"))
                && item.get("userAnswer") instanceof List<?> a && !a.isEmpty()).count());
        return dto;
    }

    private List<Map<String, Object>> buildReviewItems(String attemptId, Map<String, Boolean> marks) {
        List<Map<String, Object>> review = new ArrayList<>();
        for (AnsweredItem response : papers.read(attemptId)) {
            MockPaperItem item = response.item();
            QuestionVersion version = response.version();
            List<String> userAnswer = response.answer();
            Map<String, Object> row = new HashMap<>();
            row.put("itemId", item.getId());
            row.put("order", item.getItemOrder());
            row.put("type", version.getType());
            row.put("stem", version.getStem());
            row.put("options", JsonHelper.toMapList(version.getOptionsJson()));
            row.put("userAnswer", userAnswer);
            row.put("categoryName", version.getCategoryNameSnapshot());
            row.put("knowledgePointName", version.getKnowledgePointNameSnapshot());
            if (marks != null) {
                Boolean correct = marks.get(item.getId());
                if (correct == null) {
                    // Some historical results omit individual marks.
                    correct = !userAnswer.isEmpty() && scoringService.isCorrect(version, userAnswer);
                }
                row.put("standardAnswer", JsonHelper.toStringList(version.getStandardAnswer()));
                row.put("explanation", version.getExplanation());
                row.put("isCorrect", correct);
                row.put("earnedScore", correct ? item.getScore() : BigDecimal.ZERO);
            }
            row.put("score", item.getScore());
            review.add(row);
        }
        return review;
    }

    public PageDto<MockAttemptSummary> listRecords(int page, int pageSize) {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        Page<MockAttempt> result = attemptRepository.findByEmployeeIdOrderByCreatedAtDesc(
                employeeId, PageRequest.of(page - 1, pageSize));
        return new PageDto<>(result.getContent().stream().map(MockAttemptSummary::from).toList(),
                result.getTotalElements(), page, pageSize);
    }
}
