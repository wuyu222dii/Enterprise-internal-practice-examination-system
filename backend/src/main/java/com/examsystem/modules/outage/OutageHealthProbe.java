package com.examsystem.modules.outage;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

@Component
@ConditionalOnProperty(name = "exam.outage.probe-enabled", havingValue = "true")
public class OutageHealthProbe implements HandlerInterceptor, WebMvcConfigurer {
    private static final Logger log = LoggerFactory.getLogger(OutageHealthProbe.class);
    private final OutageService outageService;
    private final CoreFlowCheck check;
    private final MeterRegistry meters;
    private final AtomicReference<Instant> failingSince = new AtomicReference<>();
    private final Map<String, Instant> firstErrors = new HashMap<>();
    private final AtomicReference<Instant> requestFailure = new AtomicReference<>();

    public OutageHealthProbe(OutageService outageService, CoreFlowCheck check, MeterRegistry meters) {
        this.outageService = outageService;
        this.check = check;
        this.meters = meters;
        meters.gauge("exam.core.unavailable", failingSince, since -> since.get() == null ? 0 : 1);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/auth/login", "/exams/**", "/attempts/**");
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        if ("public".equals(request.getHeader("X-Exam-Entry"))) return;
        String flow = switch (request.getMethod() + " " + request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE)) {
            case "POST /auth/login" -> "login";
            case "POST /exams/{id}/attempts" -> "open";
            case "GET /exams/{id}/active-attempt", "GET /attempts/{id}", "GET /attempts/{id}/paper" -> "resume";
            case "PUT /attempts/{id}/answers/{itemId}" -> "save";
            case "POST /attempts/{id}/submit" -> "submit";
            default -> null;
        };
        if (flow == null) return;
        int status = response.getStatus();
        if (ex == null && status >= 300 && status < 500) return;
        boolean failed = ex != null || status >= 500;
        meters.counter("exam.core.requests", "flow", flow, "outcome", failed ? "error" : "success").increment();
        synchronized (firstErrors) {
            if (!failed) {
                firstErrors.remove(flow);
                return;
            }
            Instant now = Instant.now();
            Instant first = firstErrors.put(flow, now);
            if (first != null && !first.plusSeconds(10).isBefore(now)) {
                requestFailure.compareAndSet(null, first);
                firstErrors.remove(flow);
            }
        }
    }

    @Scheduled(fixedDelayString = "${exam.outage.probe-interval-ms:2000}")
    public void probe() {
        Instant started = Instant.now();
        Instant incident = requestFailure.getAndSet(null);
        if (incident == null) {
            try {
                check.verify();
                meters.counter("exam.core.probes", "outcome", "success").increment();
            } catch (RuntimeException ex) {
                incident = started;
                meters.counter("exam.core.probes", "outcome", "error").increment();
                log.error("Core flow check failed: {}", ex.getClass().getSimpleName());
            }
        }
        if (incident != null) {
            if (failingSince.compareAndSet(null, incident)) {
                log.error("Core exam service unavailable since {}", incident);
            }
            outageService.monitorFailure(failingSince.get());
            return;
        }
        // The database may have been unreachable when the first failure was observed.
        Instant start = failingSince.get();
        if (start != null) outageService.monitorFailure(start);
        if (requestFailure.get() == null) {
            outageService.healthy();
            failingSince.compareAndSet(start, null);
        }
    }
}
