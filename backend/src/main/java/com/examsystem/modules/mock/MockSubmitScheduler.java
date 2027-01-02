package com.examsystem.modules.mock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class MockSubmitScheduler {

    private static final Logger LOGGER = LoggerFactory.getLogger(MockSubmitScheduler.class);

    private final MockSubmissionService submissions;

    public MockSubmitScheduler(MockSubmissionService submissions) {
        this.submissions = submissions;
    }

    @Scheduled(fixedDelayString = "${exam.scheduler.auto-submit-ms:60000}")
    public void autoSubmitExpiredAttempts() {
        List<String> attemptIds = submissions.findExpiredAttemptIds();
        if (attemptIds.isEmpty()) {
            return;
        }

        int submitted = 0;
        for (String attemptId : attemptIds) {
            try {
                submissions.autoSubmitAttempt(attemptId);
                submitted++;
            } catch (Exception e) {
                LOGGER.warn("Auto submit failed for mock attempt {}, type={}", attemptId, e.getClass().getSimpleName());
            }
        }
        LOGGER.info("Auto submitted {} of {} expired mock attempts", submitted, attemptIds.size());
    }
}
