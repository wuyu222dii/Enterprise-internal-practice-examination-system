package com.examsystem.modules.outage;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class OutageReviewScheduler {

    private final OutageService outageService;

    OutageReviewScheduler(OutageService outageService) {
        this.outageService = outageService;
    }

    // Local and test profiles may run without the health probe. Never close an interval here.
    @Scheduled(fixedDelayString = "${exam.outage.probe-interval-ms:5000}")
    public void review() {
        outageService.reviewSealedEvents();
    }
}
