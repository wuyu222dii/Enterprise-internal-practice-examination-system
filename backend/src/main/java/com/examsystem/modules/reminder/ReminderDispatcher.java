package com.examsystem.modules.reminder;

import com.examsystem.modules.reminder.repository.ReminderSubscriptionRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Delivery never runs in an exam transaction or on the auto-submit scheduler thread. */
@Component
public class ReminderDispatcher {
    private static final Logger log = LoggerFactory.getLogger(ReminderDispatcher.class);
    private static final int BATCH_SIZE = 16;
    private static final long NOTICE_SECONDS = 1800;

    private final ReminderSubscriptionRepository subscriptions;
    private final WechatReminderGateway gateway;
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32));

    public ReminderDispatcher(ReminderSubscriptionRepository subscriptions, WechatReminderGateway gateway) {
        this.subscriptions = subscriptions;
        this.gateway = gateway;
    }

    @PreDestroy
    public void close() {
        pool.shutdownNow();
    }

    @Scheduled(fixedDelayString = "${exam.scheduler.reminders-ms:5000}")
    public void poll() {
        if (gateway.template().isEmpty() || pool.getQueue().remainingCapacity() < BATCH_SIZE) {
            return;
        }
        for (String id : subscriptions.findDue(gateway.template(), Instant.now(), BATCH_SIZE, NOTICE_SECONDS)) {
            pool.execute(() -> deliver(id));
        }
    }

    private void deliver(String id) {
        if (!subscriptions.claim(id)) {
            return;
        }
        String state = "unknown";
        try {
            var rows = subscriptions.eligibleDelivery(id, gateway.template());
            if (rows.isEmpty()) {
                state = subscriptions.suspended(id) ? "pending" : "expired";
            } else {
                var job = rows.get(0);
                var at = job.event().equals("start") ? job.start() : job.stop();
                var now = Instant.now();
                if (!at.isAfter(now)) {
                    state = "expired";
                } else if (at.isAfter(now.plusSeconds(NOTICE_SECONDS))
                        || ("deadline".equals(job.event()) && job.start().isAfter(now))) {
                    state = "pending";
                } else {
                    state = gateway.send(job.receiver(), job.exam(), job.title(), job.event(), at);
                }
            }
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("Exam reminder {} delivery not confirmed ({})", id, ex.getClass().getSimpleName());
        } finally {
            subscriptions.finish(id, state);
        }
    }
}
