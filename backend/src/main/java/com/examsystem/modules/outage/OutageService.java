package com.examsystem.modules.outage;

import com.examsystem.modules.audit.AuditService;
import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.JsonHelper;
import com.examsystem.common.PageDto;
import com.examsystem.modules.exam.ExamLifecycleSupport;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAttempt;
import com.examsystem.modules.exam.repository.ExamAttemptRepository;
import com.examsystem.modules.exam.repository.ExamRepository;
import com.examsystem.modules.outage.entity.OutageEvent;
import com.examsystem.modules.outage.entity.OutageProposal;
import com.examsystem.modules.outage.repository.OutageEventRepository;
import com.examsystem.modules.outage.repository.OutageProposalRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import com.examsystem.modules.exam.repository.ExamPublishedVersionRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class OutageService {


    private final OutageEventRepository eventRepository;
    private final OutageProposalRepository proposalRepository;
    private final ExamRepository examRepository;
    private final ExamAttemptRepository attemptRepository;
    private final ExamLifecycleSupport lifecycleSupport;
    private final AuditService auditService;
    private final ExamPublishedVersionRepository versions;
    private final Environment environment;

    public OutageService(
            OutageEventRepository eventRepository,
            OutageProposalRepository proposalRepository,
            ExamRepository examRepository,
            ExamAttemptRepository attemptRepository,
            ExamLifecycleSupport lifecycleSupport,
            AuditService auditService,
            ExamPublishedVersionRepository versions, Environment environment
    ) {
        this.eventRepository = eventRepository;
        this.proposalRepository = proposalRepository;
        this.examRepository = examRepository;
        this.attemptRepository = attemptRepository;
        this.lifecycleSupport = lifecycleSupport;
        this.auditService = auditService;
        this.versions = versions;
        this.environment = environment;
    }

    public PageDto<Map<String, Object>> listEvents(int page, int pageSize) {
        requireOutageAuthorized();
        Page<OutageEvent> result = eventRepository.findAllByOrderByCreatedAtDesc(PageRequest.of(page - 1, pageSize));
        return new PageDto<>(result.getContent().stream().map(this::eventToDto).toList(),
                result.getTotalElements(), page, pageSize);
    }

    public Map<String, Object> getEvent(String id) {
        requireOutageAuthorized();
        OutageEvent event = getEventEntity(id);
        Map<String, Object> dto = eventToDto(event);
        dto.put("proposals", proposalRepository.findByOutageEventIdOrderByVersionDesc(id).stream()
                .map(this::proposalToDto).toList());
        return dto;
    }

    @Transactional
    public void confirmProposal(String eventId, int version, String note) {
        decide(eventId, version, note, true);
    }

    @Transactional
    public void rejectProposal(String eventId, int version, String reason) {
        decide(eventId, version, reason, false);
    }

    private void decide(String eventId, int version, String note, boolean accept) {
        requireOutageAuthorized();
        if (note == null || note.isBlank()) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "请填写复核意见或驳回原因", 422);
        }
        OutageEvent event = lockEvent(eventId);
        if (version != event.getLatestProposalVersion()) throw stale();
        OutageProposal proposal = proposalRepository.findByOutageEventIdAndVersion(eventId, version)
                .orElseThrow(this::stale);
        if (accept && "resolved".equals(event.getStatus()) && "confirmed".equals(proposal.getStatus())) {
            auditService.log("outage.repeat", "OutageEvent", eventId, null, Map.of("version", version), note);
            return;
        }
        if (!"detected".equals(event.getStatus()) || event.getOpenIntervalEnd() == null
                || !"pending".equals(proposal.getStatus()) || event.getCandidateStartedAt() == null
                || !Boolean.FALSE.equals(JsonHelper.toMap(proposal.getProposalJson()).get("editable"))) {
            throw stale();
        }
        List<Exam> remaining = lockExams(JsonHelper.toStringList(event.getAffectedExamIds())).stream()
                .filter(e -> !"cancelled".equals(e.getLifecycle())).toList();
        if (remaining.isEmpty() || remaining.stream().anyMatch(e -> !"paused".equals(e.getRunStatus()))) {
            throw stale();
        }
        if (remaining.stream().anyMatch(Exam::isResultLocked)) {
            throw BusinessException.of(ErrorCode.REP_RESULT_LOCKED, "请先取消所有已锁定场次，再处置其余场次", 409);
        }
        Instant now = Instant.now();
        proposal.setStatus(accept ? "confirmed" : "rejected");
        proposal.setDecidedBy(SecurityUtils.requirePrincipal().getEmployeeId());
        proposal.setDecidedAt(now);
        if (accept) {
            for (Exam exam : remaining) compensate(exam, event.getCandidateStartedAt(), now);
            event.setStatus("resolved");
        }
        auditService.log(accept ? "outage.confirm" : "outage.reject", "OutageEvent", eventId,
                Map.of("version", version), Map.of("status", proposal.getStatus(), "decidedAt", now.toString()), note);
    }

    private BusinessException stale() {
        return BusinessException.of(ErrorCode.OPS_PROPOSAL_STALE, "提案尚未生成、已过期或已处理，请刷新", 409);
    }

    // Authenticated test fixture only. Live impact facts are supplied exclusively by the health probe.
    private void requireInjection() {
        requireOutageAuthorized();
        if (environment.getActiveProfiles().length == 0 || java.util.Arrays.stream(environment.getActiveProfiles())
                .anyMatch(profile -> !"local".equals(profile) && !"test".equals(profile))) {
            throw BusinessException.of(ErrorCode.OPS_NOT_AUTHORIZED, "正式环境仅允许系统监控触发故障", 403);
        }
    }

    @Transactional
    public void pauseExam(String examId, String reason) {
        requireInjection();
        detectAndPause(List.of(examId), Instant.now(), reason, true, "fixture");
    }

    @Transactional
    public Map<String, Object> inject(List<String> requested, Instant start, String reason) {
        requireInjection();
        if (start != null && start.isAfter(Instant.now())) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "故障开始时间不得晚于当前时间", 422);
        }
        return detectAndPause(requested, start == null ? Instant.now() : start, reason, true, "auto");
    }

    @Transactional
    public void monitorFailure(Instant start) {
        detectAndPause(List.of(), start, "核心考试流程不可用", false, "auto");
    }

    private Map<String, Object> detectAndPause(List<String> requested, Instant start, String reason,
                                               boolean recovered, String source) {
        List<String> ids = requested;
        if (ids == null || ids.isEmpty()) {
            ids = new ArrayList<>();
            for (String state : List.of("openForAttempt", "ended")) {
                for (Exam exam : examRepository.findByLifecycleAndRunStatus(state, "normal")) {
                    if (exam.getStopAttemptAt() != null && (start.isBefore(exam.getStopAttemptAt())
                            || "openForAttempt".equals(state))) ids.add(exam.getId());
                }
            }
        }
        List<String> affected = new ArrayList<>();
        for (Exam exam : lockExams(ids)) {
            if (exam.getPublishedVersionId() == null || "cancelled".equals(exam.getLifecycle())
                    || exam.isResultLocked() || "paused".equals(exam.getRunStatus())) continue;
            boolean openingAffected = exam.getStopAttemptAt() != null && start.isBefore(exam.getStopAttemptAt());
            List<ExamAttempt> attempts = attemptRepository.findByExamId(exam.getId());
            boolean missedSubmit = attempts.stream().anyMatch(a -> !a.isVoided()
                    && lifecycleSupport.shouldLockForLateOutage(a) && start.isBefore(a.getExpiresAt()));
            boolean missedDisclosure = openingAffected && attemptRepository.existsByExamIdAndReviewDisclosedAtIsNotNull(exam.getId());
            if (!openingAffected && !missedSubmit && attempts.stream().noneMatch(a ->
                    "inProgress".equals(a.getAttemptStatus()) && start.isBefore(a.getExpiresAt()))) continue;
            affected.add(exam.getId());
            exam.setRunStatus("paused");
            auditService.log("exam.pause", "Exam", exam.getId(), Map.of("runStatus", "normal"),
                    Map.of("runStatus", "paused", "candidateStartedAt", start.toString()), reason);
            if (missedSubmit || missedDisclosure) {
                exam.setResultLocked(true);
                auditService.log("exam.result_locked", "Exam", exam.getId(), Map.of("resultLocked", false),
                        Map.of("resultLocked", true, "timeout", missedSubmit, "disclosure", missedDisclosure), "OUT-01");
            }
        }
        if (affected.isEmpty()) return Map.of("status", "noop");
        OutageEvent event = new OutageEvent();
        event.setId(IdGenerator.newId("out"));
        event.setStatus("detected");
        event.setAffectedExamIds(JsonHelper.toJson(affected));
        event.setSource(source);
        event.setCandidateStartedAt(start);
        event = eventRepository.save(event);
        auditService.log("outage.detect", "OutageEvent", event.getId(), null,
                Map.of("affectedExamIds", affected, "candidateStartedAt", start.toString(), "source", source), reason);
        if (recovered) recover(event);
        return eventToDto(event);
    }

    private void recover(OutageEvent event) {
        if (event.getOpenIntervalEnd() == null) {
            event.setOpenIntervalEnd(Instant.now());
            auditService.log("outage.recovered", "OutageEvent", event.getId(), null,
                    Map.of("recoveredAt", event.getOpenIntervalEnd().toString()), null);
        }
        List<Exam> remaining = examRepository.findAllById(JsonHelper.toStringList(event.getAffectedExamIds())).stream()
                .filter(exam -> !"cancelled".equals(exam.getLifecycle())).toList();
        if (remaining.isEmpty()) {
            event.setStatus("closed");
            auditService.log("outage.close", "OutageEvent", event.getId(), null, Map.of("status", "closed"), "全部场次已取消");
            return;
        }
        int version = event.getLatestProposalVersion();
        if (version > 0 && !proposalRepository.findByOutageEventIdAndVersion(event.getId(), version)
                .map(p -> "rejected".equals(p.getStatus())).orElse(false)) return;
        List<String> attempts = remaining.stream().flatMap(exam -> attemptRepository.findByExamId(exam.getId()).stream())
                .filter(a -> "inProgress".equals(a.getAttemptStatus()) && event.getCandidateStartedAt().isBefore(a.getExpiresAt()))
                .map(ExamAttempt::getId).toList();
        OutageProposal proposal = new OutageProposal();
        proposal.setId(IdGenerator.newId("oup"));
        proposal.setOutageEventId(event.getId());
        proposal.setVersion(version + 1);
        proposal.setProposalJson(JsonHelper.toJson(Map.of(
                "evidenceVersion", version + 1,
                "candidateStartedAt", event.getCandidateStartedAt().toString(),
                "recoveredAt", event.getOpenIntervalEnd().toString(),
                "examIds", remaining.stream().map(Exam::getId).toList(), "attemptIds", attempts,
                "estimatedSeconds", seconds(event.getCandidateStartedAt(), Instant.now()),
                "editable", false, "source", event.getSource())));
        proposalRepository.save(proposal);
        event.setLatestProposalVersion(version + 1);
        auditService.log(version == 0 ? "outage.proposal" : "outage.review", "OutageEvent", event.getId(), null,
                Map.of("version", version + 1, "affectedAttempts", attempts.size()), null);
    }

    @Transactional
    public void healthy() {
        for (String id : eventRepository.pendingEventIds()) {
            OutageEvent locked = lockEvent(id);
            if ("detected".equals(locked.getStatus()) && locked.getCandidateStartedAt() != null) recover(locked);
        }
    }

    // Test/local profiles can run without the probe. Only revisit intervals already sealed by the monitor.
    @Scheduled(fixedDelayString = "${exam.outage.probe-interval-ms:5000}")
    @Transactional
    public void reviewSealedEvents() {
        for (String id : eventRepository.pendingEventIds()) {
            OutageEvent locked = lockEvent(id);
            if ("detected".equals(locked.getStatus()) && locked.getOpenIntervalEnd() != null) recover(locked);
        }
    }

    private void compensate(Exam exam, Instant start, Instant restored) {
        Instant published = versions.findById(exam.getPublishedVersionId()).orElseThrow().getPublishedAt();
        Instant originalStop = exam.getStopAttemptAt();
        int openingSeconds = 0;
        if (originalStop != null && start.isBefore(originalStop)) {
            Instant from = start.isAfter(published) ? start : published;
            if (exam.getOpenStartAt() != null && exam.getOpenStartAt().isAfter(from)) from = exam.getOpenStartAt();
            openingSeconds = seconds(from, restored);
            exam.setStopAttemptAt(originalStop.plusSeconds(openingSeconds));
            if (restored.isBefore(exam.getStopAttemptAt())) exam.setLifecycle("openForAttempt");
        }
        Map<String, Integer> adjustments = new HashMap<>();
        for (ExamAttempt attempt : attemptRepository.findByExamId(exam.getId())) {
            if (!"inProgress".equals(attempt.getAttemptStatus()) || !start.isBefore(attempt.getExpiresAt())) continue;
            int extension = seconds(start.isAfter(attempt.getStartedAt()) ? start : attempt.getStartedAt(), restored);
            attempt.setExpiresAt(attempt.getExpiresAt().plusSeconds(extension));
            attempt.setCompensationSeconds(attempt.getCompensationSeconds() + extension);
            adjustments.put(attempt.getId(), extension);
        }
        exam.setRunStatus("normal");
        auditService.log("exam.resume", "Exam", exam.getId(), Map.of("runStatus", "paused"),
                Map.of("restoredAt", restored.toString(), "openingSeconds", openingSeconds, "attemptSeconds", adjustments), null);
    }

    private int seconds(Instant from, Instant to) {
        Duration duration = Duration.between(from, to);
        return duration.isNegative() ? 0 : Math.toIntExact(duration.getSeconds() + (duration.getNano() > 0 ? 1 : 0));
    }

    private OutageEvent lockEvent(String id) {
        return eventRepository.findLockedById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "故障事件不存在", 404));
    }

    private List<Exam> lockExams(List<String> ids) {
        return ids.stream().distinct().sorted().map(examRepository::findLockedById)
                .flatMap(java.util.Optional::stream).toList();
    }

    private void requireOutageAuthorized() {
        var principal = SecurityUtils.requirePrincipal();
        if (!principal.isAdmin() || !principal.isHasOutageDisposition()) {
            throw BusinessException.of(ErrorCode.OPS_NOT_AUTHORIZED, "无故障处置权限", 403);
        }
    }

    private OutageEvent getEventEntity(String id) {
        return eventRepository.findById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "故障事件不存在", 404));
    }

    private Map<String, Object> eventToDto(OutageEvent event) {
        Map<String, Object> dto = new HashMap<>();
        dto.put("id", event.getId());
        dto.put("status", event.getStatus());
        dto.put("affectedExamIds", JsonHelper.toStringList(event.getAffectedExamIds()));
        dto.put("latestProposalVersion", event.getLatestProposalVersion());
        dto.put("source", event.getSource());
        dto.put("candidateStartedAt", event.getCandidateStartedAt());
        dto.put("openIntervalEnd", event.getOpenIntervalEnd());
        dto.put("lockedExamIds", examRepository.findAllById(JsonHelper.toStringList(event.getAffectedExamIds())).stream()
                .filter(e -> e.isResultLocked() && !"cancelled".equals(e.getLifecycle())).map(Exam::getId).toList());
        String phase = event.getStatus();
        if ("detected".equals(phase) && event.getOpenIntervalEnd() != null) {
            phase = proposalRepository.findByOutageEventIdAndVersion(event.getId(), event.getLatestProposalVersion())
                    .map(p -> "rejected".equals(p.getStatus()) ? "underReview" : "awaitingConfirmation").orElse("detected");
        }
        dto.put("phase", phase);
        dto.put("createdAt", event.getCreatedAt());
        return dto;
    }

    private Map<String, Object> proposalToDto(OutageProposal proposal) {
        Map<String, Object> dto = new HashMap<>();
        dto.put("id", proposal.getId());
        dto.put("version", proposal.getVersion());
        dto.put("status", proposal.getStatus());
        dto.put("proposal", JsonHelper.parse(proposal.getProposalJson()));
        dto.put("editable", false);
        dto.put("decidedAt", proposal.getDecidedAt());
        return dto;
    }
}
