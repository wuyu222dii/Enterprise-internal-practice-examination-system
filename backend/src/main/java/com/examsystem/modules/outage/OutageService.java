package com.examsystem.modules.outage;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.JsonHelper;
import com.examsystem.common.PageDto;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.exam.ExamLifecycleSupport;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAttempt;
import com.examsystem.modules.exam.repository.ExamAttemptRepository;
import com.examsystem.modules.exam.repository.ExamPublishedVersionRepository;
import com.examsystem.modules.exam.repository.ExamRepository;
import com.examsystem.modules.outage.dto.OutageDetection;
import com.examsystem.modules.outage.entity.OutageEvent;
import com.examsystem.modules.outage.entity.OutageProposal;
import com.examsystem.modules.outage.repository.OutageEventRepository;
import com.examsystem.modules.outage.repository.OutageProposalRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.core.env.Environment;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class OutageService {

    private static final String DETECTED = "detected";
    private static final String PAUSED = "paused";
    private static final String CANCELLED = "cancelled";
    private static final String REJECTED = "rejected";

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
            ExamPublishedVersionRepository versions,
            Environment environment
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

    public PageDto<OutageDetection.Event> listEvents(int page, int pageSize) {
        requireOutageAuthorized();
        Page<OutageEvent> result = eventRepository.findAllByOrderByCreatedAtDesc(PageRequest.of(page - 1, pageSize));
        return new PageDto<>(result.getContent().stream().map(event -> eventToDto(event, null)).toList(),
                result.getTotalElements(), page, pageSize);
    }

    public OutageDetection.Event getEvent(String id) {
        requireOutageAuthorized();
        OutageEvent event = getEventEntity(id);
        List<OutageDetection.Proposal> proposals = proposalRepository.findByOutageEventIdOrderByVersionDesc(id)
                .stream().map(this::proposalToDto).toList();
        return eventToDto(event, proposals);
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
        if (version != event.getLatestProposalVersion()) {
            throw stale();
        }
        OutageProposal proposal = proposalRepository.findByOutageEventIdAndVersion(eventId, version)
                .orElseThrow(this::stale);
        if (accept && "resolved".equals(event.getStatus()) && "confirmed".equals(proposal.getStatus())) {
            auditService.log("outage.repeat", "OutageEvent", eventId, null, Map.of("version", version), note);
            return;
        }
        if (!DETECTED.equals(event.getStatus()) || event.getOpenIntervalEnd() == null
                || !"pending".equals(proposal.getStatus()) || event.getCandidateStartedAt() == null
                || !Boolean.FALSE.equals(JsonHelper.toMap(proposal.getProposalJson()).get("editable"))) {
            throw stale();
        }
        List<Exam> remaining = lockExams(JsonHelper.toStringList(event.getAffectedExamIds())).stream()
                .filter(e -> !CANCELLED.equals(e.getLifecycle())).toList();
        if (remaining.isEmpty() || remaining.stream().anyMatch(e -> !PAUSED.equals(e.getRunStatus()))) {
            throw stale();
        }
        if (remaining.stream().anyMatch(Exam::isResultLocked)) {
            throw BusinessException.of(ErrorCode.REP_RESULT_LOCKED, "请先取消所有已锁定场次，再处置其余场次", 409);
        }
        Instant now = Instant.now();
        proposal.setStatus(accept ? "confirmed" : REJECTED);
        proposal.setDecidedBy(SecurityUtils.requirePrincipal().getEmployeeId());
        proposal.setDecidedAt(now);
        if (accept) {
            OutageCompensation compensation = new OutageCompensation(event.getCandidateStartedAt(), now);
            for (Exam exam : remaining) {
                compensate(exam, compensation);
            }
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
        if (environment.getActiveProfiles().length == 0 || Arrays.stream(environment.getActiveProfiles())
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
    public OutageDetection inject(List<String> requested, Instant start, String reason) {
        requireInjection();
        if (start != null && start.isAfter(Instant.now())) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "故障开始时间不得晚于当前时间", 422);
        }
        OutageEvent event = detectAndPause(requested, start == null ? Instant.now() : start, reason, true, "auto");
        return event == null ? new OutageDetection.NoImpact("noop") : eventToDto(event, null);
    }

    @Transactional
    public void monitorFailure(Instant start) {
        detectAndPause(List.of(), start, "核心考试流程不可用", false, "auto");
    }

    private OutageEvent detectAndPause(List<String> requested, Instant start, String reason,
                                       boolean recovered, String source) {
        List<String> ids = requested == null || requested.isEmpty() ? candidateExamIds(start) : requested;
        List<String> affected = pauseAffectedExams(ids, start, reason);
        if (affected.isEmpty()) {
            return null;
        }
        OutageEvent event = new OutageEvent();
        event.setId(IdGenerator.newId("out"));
        event.setStatus(DETECTED);
        event.setAffectedExamIds(JsonHelper.toJson(affected));
        event.setSource(source);
        event.setCandidateStartedAt(start);
        event = eventRepository.save(event);
        auditService.log("outage.detect", "OutageEvent", event.getId(), null,
                Map.of("affectedExamIds", affected, "candidateStartedAt", start.toString(), "source", source), reason);
        if (recovered) {
            recover(event);
        }
        return event;
    }

    private List<String> candidateExamIds(Instant start) {
        List<String> ids = new ArrayList<>();
        for (String state : List.of("openForAttempt", "ended")) {
            for (Exam exam : examRepository.findByLifecycleAndRunStatus(state, "normal")) {
                if (exam.getStopAttemptAt() != null && (start.isBefore(exam.getStopAttemptAt())
                        || "openForAttempt".equals(state))) {
                    ids.add(exam.getId());
                }
            }
        }
        return ids;
    }

    private List<String> pauseAffectedExams(List<String> ids, Instant start, String reason) {
        List<String> affected = new ArrayList<>();
        for (Exam exam : lockExams(ids)) {
            if (exam.getPublishedVersionId() == null || CANCELLED.equals(exam.getLifecycle())
                    || exam.isResultLocked() || PAUSED.equals(exam.getRunStatus())) {
                continue;
            }
            boolean openingAffected = exam.getStopAttemptAt() != null && start.isBefore(exam.getStopAttemptAt());
            List<ExamAttempt> attempts = attemptRepository.findByExamId(exam.getId());
            boolean missedSubmit = attempts.stream().anyMatch(a -> !a.isVoided()
                    && lifecycleSupport.shouldLockForLateOutage(a) && start.isBefore(a.getExpiresAt()));
            boolean missedDisclosure = openingAffected
                    && attemptRepository.existsByExamIdAndReviewDisclosedAtIsNotNull(exam.getId());
            if (!openingAffected && !missedSubmit
                    && attempts.stream().noneMatch(a -> OutageCompensation.affected(a, start))) {
                continue;
            }
            affected.add(exam.getId());
            exam.setRunStatus(PAUSED);
            auditService.log("exam.pause", "Exam", exam.getId(), Map.of("runStatus", "normal"),
                    Map.of("runStatus", PAUSED, "candidateStartedAt", start.toString()), reason);
            if (missedSubmit || missedDisclosure) {
                exam.setResultLocked(true);
                auditService.log("exam.result_locked", "Exam", exam.getId(), Map.of("resultLocked", false),
                        Map.of("resultLocked", true, "timeout", missedSubmit, "disclosure", missedDisclosure), "OUT-01");
            }
        }
        return affected;
    }

    private void recover(OutageEvent event) {
        if (event.getOpenIntervalEnd() == null) {
            event.setOpenIntervalEnd(Instant.now());
            auditService.log("outage.recovered", "OutageEvent", event.getId(), null,
                    Map.of("recoveredAt", event.getOpenIntervalEnd().toString()), null);
        }
        List<Exam> remaining = examRepository.findAllById(JsonHelper.toStringList(event.getAffectedExamIds())).stream()
                .filter(exam -> !CANCELLED.equals(exam.getLifecycle())).toList();
        if (remaining.isEmpty()) {
            event.setStatus("closed");
            auditService.log("outage.close", "OutageEvent", event.getId(), null, Map.of("status", "closed"), "全部场次已取消");
            return;
        }
        int version = event.getLatestProposalVersion();
        if (version > 0 && !proposalRepository.findByOutageEventIdAndVersion(event.getId(), version)
                .map(p -> REJECTED.equals(p.getStatus())).orElse(false)) {
            return;
        }
        List<String> attempts = remaining.stream().flatMap(exam -> attemptRepository.findByExamId(exam.getId()).stream())
                .filter(a -> OutageCompensation.affected(a, event.getCandidateStartedAt()))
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
                "estimatedSeconds", OutageCompensation.seconds(event.getCandidateStartedAt(), Instant.now()),
                "editable", false, "source", event.getSource())));
        proposalRepository.save(proposal);
        event.setLatestProposalVersion(version + 1);
        auditService.log(version == 0 ? "outage.proposal" : "outage.review", "OutageEvent", event.getId(), null,
                Map.of("version", version + 1, "affectedAttempts", attempts.size()), null);
    }

    @Transactional
    public void healthy() {
        reviewPendingEvents(false);
    }

    @Transactional
    public void reviewSealedEvents() {
        reviewPendingEvents(true);
    }

    private void reviewPendingEvents(boolean sealedOnly) {
        for (String id : eventRepository.pendingEventIds()) {
            OutageEvent locked = lockEvent(id);
            boolean eligible = sealedOnly ? locked.getOpenIntervalEnd() != null : locked.getCandidateStartedAt() != null;
            if (DETECTED.equals(locked.getStatus()) && eligible) {
                recover(locked);
            }
        }
    }

    private void compensate(Exam exam, OutageCompensation compensation) {
        Instant published = versions.findById(exam.getPublishedVersionId()).orElseThrow().getPublishedAt();
        int openingSeconds = compensation.extendOpening(exam, published);
        Map<String, Integer> adjustments = compensation.extendAttempts(attemptRepository.findByExamId(exam.getId()));
        exam.setRunStatus("normal");
        auditService.log("exam.resume", "Exam", exam.getId(), Map.of("runStatus", PAUSED),
                Map.of("restoredAt", compensation.restoredAt().toString(), "openingSeconds", openingSeconds,
                        "attemptSeconds", adjustments), null);
    }

    private OutageEvent lockEvent(String id) {
        return eventRepository.findLockedById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "故障事件不存在", 404));
    }

    // Always acquire exam locks in the same order when concurrent events overlap.
    private List<Exam> lockExams(List<String> ids) {
        return ids.stream().distinct().sorted().map(examRepository::findLockedById)
                .flatMap(Optional::stream).toList();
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

    private OutageDetection.Event eventToDto(OutageEvent event, List<OutageDetection.Proposal> proposals) {
        List<String> affected = JsonHelper.toStringList(event.getAffectedExamIds());
        List<String> locked = examRepository.findAllById(affected).stream()
                .filter(e -> e.isResultLocked() && !CANCELLED.equals(e.getLifecycle())).map(Exam::getId).toList();
        String phase = event.getStatus();
        if (DETECTED.equals(phase) && event.getOpenIntervalEnd() != null) {
            phase = proposalRepository.findByOutageEventIdAndVersion(event.getId(), event.getLatestProposalVersion())
                    .map(p -> REJECTED.equals(p.getStatus()) ? "underReview" : "awaitingConfirmation").orElse(DETECTED);
        }
        return new OutageDetection.Event(event.getId(), event.getStatus(), affected, event.getLatestProposalVersion(),
                event.getSource(), event.getCandidateStartedAt(), event.getOpenIntervalEnd(), locked, phase,
                event.getCreatedAt(), proposals);
    }

    private OutageDetection.Proposal proposalToDto(OutageProposal proposal) {
        return new OutageDetection.Proposal(proposal.getId(), proposal.getVersion(), proposal.getStatus(),
                JsonHelper.parse(proposal.getProposalJson()), false, proposal.getDecidedAt());
    }
}
