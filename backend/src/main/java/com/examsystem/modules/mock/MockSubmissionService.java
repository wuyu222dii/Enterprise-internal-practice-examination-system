package com.examsystem.modules.mock;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.JsonHelper;
import com.examsystem.modules.mock.MockPaperReader.AnsweredItem;
import com.examsystem.modules.mock.dto.MockAttemptSummary;
import com.examsystem.modules.mock.entity.MockAttempt;
import com.examsystem.modules.mock.entity.MockPaperItem;
import com.examsystem.modules.mock.entity.MockResult;
import com.examsystem.modules.mock.repository.MockAttemptRepository;
import com.examsystem.modules.mock.repository.MockResultRepository;
import com.examsystem.modules.scoring.ScoringService;
import com.examsystem.security.SecurityUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
class MockSubmissionService {
    private final MockAttemptRepository attemptRepository;
    private final MockResultRepository resultRepository;
    private final MockPaperReader papers;
    private final ScoringService scoringService;

    MockSubmissionService(
            MockAttemptRepository attemptRepository,
            MockResultRepository resultRepository,
            MockPaperReader papers,
            ScoringService scoringService
    ) {
        this.attemptRepository = attemptRepository;
        this.resultRepository = resultRepository;
        this.papers = papers;
        this.scoringService = scoringService;
    }

    @Transactional
    public MockAttemptSummary submit(String attemptId) {
        MockAttempt attempt = lockOwnedAttempt(attemptId);
        finishAttempt(attempt);
        return MockAttemptSummary.from(attempt);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void autoSubmitAttempt(String attemptId) {
        MockAttempt attempt = lockAttempt(attemptId);
        finishIfExpired(attempt);
    }

    // Callers have already locked this attempt within their transaction.
    void finishIfExpired(MockAttempt attempt) {
        if (!Instant.now().isBefore(attempt.getExpiresAt())) {
            finishAttempt(attempt);
        }
    }

    private void finishAttempt(MockAttempt attempt) {
        if (!MockAttempt.IN_PROGRESS.equals(attempt.getStatus())) {
            return;
        }
        attempt.setStatus(MockAttempt.COMPLETED);
        attemptRepository.save(attempt);
        scoreAttempt(attempt);
    }

    @Transactional
    public MockAttemptSummary abandon(String attemptId) {
        MockAttempt attempt = lockOwnedAttempt(attemptId);
        Instant now = Instant.now();
        if (!now.isBefore(attempt.getExpiresAt())) {
            finishAttempt(attempt);
        } else if (MockAttempt.IN_PROGRESS.equals(attempt.getStatus())) {
            attempt.setStatus(MockAttempt.TERMINATED);
            attempt.setTerminateReason("abandoned");
            attempt.setTerminatedAt(now);
        }
        return MockAttemptSummary.from(attempt);
    }

    public List<String> findExpiredAttemptIds() {
        return attemptRepository.findByStatusAndExpiresAtBefore(MockAttempt.IN_PROGRESS, Instant.now()).stream()
                .map(MockAttempt::getId)
                .toList();
    }

    private void scoreAttempt(MockAttempt attempt) {
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal max = BigDecimal.ZERO;
        List<Map<String, Object>> details = new ArrayList<>();

        for (AnsweredItem row : papers.read(attempt.getId())) {
            MockPaperItem item = row.item();
            max = max.add(item.getScore());
            boolean correct = !row.answer().isEmpty() && scoringService.isCorrect(row.version(), row.answer());
            if (correct) {
                total = total.add(item.getScore());
            }
            details.add(Map.of("itemId", item.getId(), "isCorrect", correct));
        }

        MockResult result = new MockResult();
        result.setId(IdGenerator.newId("mkr"));
        result.setMockAttemptId(attempt.getId());
        result.setTotalScore(total);
        result.setMaxScore(max);
        result.setDetailJson(JsonHelper.toJson(details));
        resultRepository.save(result);
    }

    private MockAttempt lockAttempt(String id) {
        return attemptRepository.findLockedById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "模拟尝试不存在", 404));
    }

    MockAttempt lockOwnedAttempt(String id) {
        MockAttempt attempt = lockAttempt(id);
        if (!attempt.getEmployeeId().equals(SecurityUtils.getCurrentEmployeeId())) {
            throw BusinessException.of(ErrorCode.SEC_FORBIDDEN, "只能操作本人模拟", 403);
        }
        return attempt;
    }
}
