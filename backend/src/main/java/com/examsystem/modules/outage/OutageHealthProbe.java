package com.examsystem.modules.outage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

@Component
@ConditionalOnProperty(name = "exam.outage.probe-enabled", havingValue = "true")
public class OutageHealthProbe {

    private static final Logger log = LoggerFactory.getLogger(OutageHealthProbe.class);

    private final DataSource dataSource;
    private final OutageService outageService;
    private final AtomicReference<Instant> failingSince = new AtomicReference<>();

    public OutageHealthProbe(
            DataSource dataSource,
            OutageService outageService
    ) {
        this.dataSource = dataSource;
        this.outageService = outageService;
    }

    @Scheduled(fixedDelayString = "${exam.outage.probe-interval-ms:5000}")
    public void probe() {
        Instant checkedAt = Instant.now();
        if (healthy()) {
            Instant start = failingSince.get();
            // If the database itself was unavailable, persist the original impact time upon recovery.
            if (start != null) outageService.monitorFailure(start, true);
            outageService.healthy();
            failingSince.compareAndSet(start, null);
            return;
        }
        Instant started = failingSince.updateAndGet(current -> current == null ? checkedAt : current);
        log.error("Health probe failed; pausing affected exams since {}", started);
        outageService.monitorFailure(started, false);
    }

    private boolean healthy() {
        try (Connection connection = dataSource.getConnection()) {
            return connection.isValid(2);
        } catch (Exception e) {
            log.warn("Health probe database check failed", e);
            return false;
        }
    }
}
