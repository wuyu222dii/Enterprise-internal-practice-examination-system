package com.examsystem.modules.outage;

import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAttempt;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** An interruption ends when the decision restores service, not when the probe first recovers. */
record OutageCompensation(Instant startedAt, Instant restoredAt) {

    int extendOpening(Exam exam, Instant publishedAt) {
        Instant originalStop = exam.getStopAttemptAt();
        if (originalStop == null || !startedAt.isBefore(originalStop)) {
            return 0;
        }
        Instant from = startedAt.isAfter(publishedAt) ? startedAt : publishedAt;
        if (exam.getOpenStartAt() != null && exam.getOpenStartAt().isAfter(from)) {
            from = exam.getOpenStartAt();
        }
        int extension = seconds(from, restoredAt);
        exam.setStopAttemptAt(originalStop.plusSeconds(extension));
        if (restoredAt.isBefore(exam.getStopAttemptAt())) {
            exam.setLifecycle("openForAttempt");
        }
        return extension;
    }

    Map<String, Integer> extendAttempts(List<ExamAttempt> attempts) {
        Map<String, Integer> adjustments = new HashMap<>();
        for (ExamAttempt attempt : attempts) {
            if (!affected(attempt, startedAt)) {
                continue;
            }
            Instant from = startedAt.isAfter(attempt.getStartedAt()) ? startedAt : attempt.getStartedAt();
            int extension = seconds(from, restoredAt);
            attempt.setExpiresAt(attempt.getExpiresAt().plusSeconds(extension));
            attempt.setCompensationSeconds(attempt.getCompensationSeconds() + extension);
            adjustments.put(attempt.getId(), extension);
        }
        return adjustments;
    }

    static boolean affected(ExamAttempt attempt, Instant start) {
        return "inProgress".equals(attempt.getAttemptStatus()) && start.isBefore(attempt.getExpiresAt());
    }

    static int seconds(Instant from, Instant to) {
        Duration duration = Duration.between(from, to);
        return duration.isNegative() ? 0 : Math.toIntExact(duration.getSeconds() + (duration.getNano() > 0 ? 1 : 0));
    }
}
