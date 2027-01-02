package com.examsystem.modules.exam;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.JsonHelper;
import com.examsystem.common.PageDto;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAssignment;
import com.examsystem.modules.exam.entity.ExamAttempt;
import com.examsystem.modules.exam.entity.ExamPublishedVersion;
import com.examsystem.modules.exam.repository.ExamAssignmentRepository;
import com.examsystem.modules.exam.repository.ExamAttemptRepository;
import com.examsystem.modules.exam.repository.ExamPublishedVersionRepository;
import com.examsystem.modules.exam.repository.ExamRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class ExamTaskService {

    private final ExamScores examScores;
    private final ExamRepository examRepository;
    private final ExamPublishedVersionRepository publishedVersionRepository;
    private final ExamAssignmentRepository assignmentRepository;
    private final ExamAttemptRepository attemptRepository;
    private final ExamPaperService papers;
    private final ExamResultService resultService;
    private final ExamAccess access;
    private final ExamView examView;

    public ExamTaskService(
            ExamScores examScores,
            ExamRepository examRepository,
            ExamPublishedVersionRepository publishedVersionRepository,
            ExamAssignmentRepository assignmentRepository,
            ExamAttemptRepository attemptRepository,
            ExamPaperService papers,
            ExamResultService resultService,
            ExamAccess access,
            ExamView examView
    ) {
        this.examScores = examScores;
        this.examRepository = examRepository;
        this.publishedVersionRepository = publishedVersionRepository;
        this.assignmentRepository = assignmentRepository;
        this.attemptRepository = attemptRepository;
        this.papers = papers;
        this.resultService = resultService;
        this.access = access;
        this.examView = examView;
    }

    public List<Map<String, Object>> listExamTasks() {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        List<ExamAssignment> assignments = assignmentRepository.findByEmployeeId(employeeId);
        if (assignments.isEmpty()) {
            return List.of();
        }

        Set<String> versionIds = assignments.stream()
                .map(ExamAssignment::getPublishedVersionId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<String> examIds = publishedVersionRepository.findAllById(versionIds).stream()
                .map(ExamPublishedVersion::getExamId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return examRepository.findAllById(examIds).stream()
                .map(exam -> employeeExamToDto(exam, employeeId))
                .toList();
    }

    public Map<String, Object> getExamTaskDetail(String id) {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        Exam exam = access.requireAssignedEmployeeExam(id, employeeId);
        return employeeExamToDto(exam, employeeId);
    }

    public Map<String, Object> locateExamByCode(String examCode) {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        if (examCode == null || examCode.isBlank()) {
            throw access.examNotFoundForEmployee();
        }
        Exam exam = examRepository.findByExamCode(examCode.trim().toUpperCase())
                .orElseThrow(access::examNotFoundForEmployee);
        access.requireAssignedEmployeeExam(exam.getId(), employeeId);
        return employeeExamToDto(exam, employeeId);
    }

    @Transactional(readOnly = true)
    public PageDto<Map<String, Object>> listExamRecords(int page, int pageSize) {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "页码须大于零，每页限 1 至 100 条记录", 422);
        }
        Page<ExamAttempt> result = attemptRepository.findByEmployeeIdOrderByCreatedAtDesc(
                employeeId, PageRequest.of(page - 1, pageSize));
        Set<String> examIds = result.getContent().stream()
                .map(ExamAttempt::getExamId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, Exam> exams = examRepository.findAllById(examIds).stream()
                .collect(Collectors.toMap(Exam::getId, exam -> exam));
        Set<String> versionIds = result.getContent().stream()
                .map(ExamAttempt::getPublishedVersionId)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, ExamPublishedVersion> versions = publishedVersionRepository.findAllById(versionIds).stream()
                .collect(Collectors.toMap(ExamPublishedVersion::getId, version -> version));
        Map<String, ExamScores.Employee> histories = new HashMap<>();
        Instant now = Instant.now();
        return new PageDto<>(result.getContent().stream()
                .map(attempt -> resultService.attemptSummaryToDto(
                        attempt,
                        exams.get(attempt.getExamId()),
                        versions.get(attempt.getPublishedVersionId()),
                        histories.computeIfAbsent(attempt.getExamId(), id -> examScores.employee(id, employeeId)),
                        now, false))
                .toList(),
                result.getTotalElements(), page, pageSize);
    }

    public Map<String, Object> getActiveAttemptForExam(String examId) {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        Exam exam = access.requireAssignedEmployeeExam(examId, employeeId);
        if (Exam.CANCELLED.equals(exam.getLifecycle()) || exam.isResultLocked()) {
            return Collections.emptyMap();
        }
        List<String> activeStatuses = List.of(ExamAttempt.IN_PROGRESS, ExamAttempt.SUBMITTING);
        return attemptRepository.findByExamIdAndEmployeeIdAndAttemptStatusIn(examId, employeeId, activeStatuses)
                .map(papers::buildStartResponse)
                .orElse(Collections.emptyMap());
    }

    private Map<String, Object> employeeExamToDto(Exam exam, String employeeId) {
        Map<String, Object> dto = examView.examToDto(exam);
        ExamScores.Employee history = examScores.employee(exam.getId(), employeeId);
        var published = publishedVersionRepository.findById(exam.getPublishedVersionId());
        Map<String, Object> config = published.map(version -> JsonHelper.toMap(version.getConfigJson())).orElse(Map.of());
        examView.putEligibility(dto, exam, history, config);
        ExamAttempt latest = history.latestAttempt();
        if (latest != null) {
            dto.put("latestAttemptId", latest.getId());
            dto.put("attemptStatus", latest.getAttemptStatus());
            if (latest.isVoided() && !Exam.CANCELLED.equals(exam.getLifecycle())) {
                dto.put("employeeVisibleReason", latest.getEmployeeVisibleReason());
            }
        }
        String lifecycle = String.valueOf(dto.get("lifecycle"));
        boolean available = published.isPresent() && history.officialAttempt() != null
                && exam.getPublishedVersionId().equals(history.officialAttempt().getPublishedVersionId())
                && examView.canRevealResult(dto, exam, history);
        var flags = ExamResultVisibility.flags(ExamConfig.section(config, "resultPolicy"), available, lifecycle);
        dto.put("reviewAvailable", List.of("showScore", "showCorrectCount", "showWrongCount", "perItemReviewAllowed")
                .stream().anyMatch(flag -> ExamResultVisibility.flag(flags, flag))
                || (ExamResultVisibility.flag(flags, "passConclusionVisible") && ExamScores.passingScore(config) != null));
        return dto;
    }
}
