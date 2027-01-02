package com.examsystem.modules.exam;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.JsonHelper;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAssignment;
import com.examsystem.modules.exam.entity.ExamPublishedVersion;
import com.examsystem.modules.exam.repository.ExamAssignmentRepository;
import com.examsystem.modules.exam.repository.ExamPaperItemRepository;
import com.examsystem.modules.exam.repository.ExamPublishedVersionRepository;
import com.examsystem.modules.exam.repository.ExamRepository;
import com.examsystem.modules.exam.repository.ExamRuleLineRepository;
import com.examsystem.modules.organization.repository.EmployeeRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class ExamMakeupService {
    private final ExamRepository exams;
    private final ExamAssignmentRepository assignments;
    private final ExamPublishedVersionRepository snapshots;
    private final ExamRuleLineRepository rules;
    private final ExamPaperItemRepository paper;
    private final EmployeeRepository employees;
    private final ExamLifecycleSupport lifecycle;
    private final AuditService audit;

    public ExamMakeupService(ExamRepository exams, ExamAssignmentRepository assignments,
            ExamPublishedVersionRepository snapshots, ExamRuleLineRepository rules,
            ExamPaperItemRepository paper,
            EmployeeRepository employees, ExamLifecycleSupport lifecycle, AuditService audit) {
        this.exams = exams;
        this.assignments = assignments;
        this.snapshots = snapshots;
        this.rules = rules;
        this.paper = paper;
        this.employees = employees;
        this.lifecycle = lifecycle;
        this.audit = audit;
    }

    public record CopyRequest(boolean makeup, List<String> employeeIds) {}
    public record Candidate(String employeeId, String employeeNo, String displayName, String departmentPath,
                            String status, boolean active, boolean passed) {}
    public record Round(String id, String title, String lifecycle) {}
    public record Coverage(String rootExamId, int assignedCount, int passedCount, int pendingCount,
                           boolean canMakeup, List<Round> rounds, List<Candidate> employees) {
        Set<String> eligible(boolean includeNoScore) {
            if (!canMakeup) throw invalid("请等待上一轮考试结束，再安排补考");
            return employees.stream().filter(p -> p.active && !p.passed)
                    .filter(p -> includeNoScore || !"无有效成绩".equals(p.status))
                    .map(Candidate::employeeId).collect(Collectors.toCollection(LinkedHashSet::new));
        }
    }

    private static BusinessException invalid(String message) {
        return BusinessException.of(ErrorCode.VALIDATION_ERROR, message, 422);
    }

    private Exam exam(String id) {
        return exams.findById(id).orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "考试不存在", 404));
    }

    @Transactional
    public Map<String, Object> copy(String id, CopyRequest request) {
        SecurityUtils.requireAdmin();
        Exam source = exam(id);
        boolean makeup = request != null && request.makeup();
        Map<String, Object> config = copyConfiguration(source);
        Exam draft = new Exam();
        draft.setId(IdGenerator.newId("exm"));
        String suffix = makeup ? " · 补考" : " · 副本";
        String title = source.getTitle();
        draft.setTitle(title.substring(0, Math.min(title.length(), 300 - suffix.length())) + suffix);
        draft.setDescription(source.getDescription());
        draft.setCreatedBy(SecurityUtils.getCurrentEmployeeId());
        if (makeup) {
            Coverage group = coverage(id);
            boolean explicit = request.employeeIds() != null;
            var eligible = group.eligible(explicit);
            Set<String> selected = explicit ? new LinkedHashSet<>(request.employeeIds()) : eligible;
            if (selected.isEmpty() || !eligible.containsAll(selected)) {
                throw invalid("请选择原名单中在职、未达标的员工，无有效成绩者需单独勾选");
            }
            draft.setMakeupOf(group.rootExamId());
            config.put("assignments", Map.of("mode", "selected", "employeeIds", selected));
        }
        draft.setWizardConfig(JsonHelper.toJson(config));
        exams.save(draft);
        audit.log(makeup ? "exam.makeup.create" : "exam.copy", "Exam", draft.getId(), null,
                Map.of("sourceExamId", id, "makeup", makeup), null);
        return Map.of("id", draft.getId(), "title", draft.getTitle(), "lifecycle", Exam.DRAFT);
    }

    private Map<String, Object> copyConfiguration(Exam source) {
        var config = new LinkedHashMap<>(JsonHelper.toMap(source.getWizardConfig()));
        config.keySet().retainAll(Set.of("rules", "resultPolicy", "assignments"));
        String versionId = source.getPublishedVersionId();
        if (versionId == null) return config;
        // Early published exams only have a snapshot. Recover editable settings, never the frozen candidate pool.
        var published = snapshot(source);
        if (!config.containsKey("rules")) {
            var settings = new LinkedHashMap<>(published);
            settings.keySet().retainAll(Set.of("durationMinutes", "maxAttempts", "passingScore"));
            var lines = rules.findByPublishedVersionIdOrderByLineOrderAsc(versionId).stream().map(rule -> {
                var filter = new LinkedHashMap<>(JsonHelper.toMap(rule.getFilterJson()));
                filter.remove("candidateVersionIds");
                filter.put("drawCount", rule.getDrawCount());
                filter.put("scorePerQuestion", rule.getScorePerQuestion());
                return filter;
            }).toList();
            if (lines.size() == 1 && "all".equals(lines.get(0).get("selection"))) {
                settings.put("paperMode", "fixedBank");
                settings.put("fixedBankId", lines.get(0).get("bankId"));
                settings.put("scorePerQuestion", lines.get(0).get("scorePerQuestion"));
            } else {
                settings.put("ruleLines", lines);
            }
            config.put("rules", settings);
        }
        if (published.containsKey("resultPolicy")) config.putIfAbsent("resultPolicy", published.get("resultPolicy"));
        config.computeIfAbsent("assignments", key -> Map.of("mode", "selected", "employeeIds",
                assignments.findByPublishedVersionId(versionId).stream().map(ExamAssignment::getEmployeeId).toList()));
        return config;
    }

    @Transactional(readOnly = true)
    public Coverage coverage(String id) {
        SecurityUtils.requireAdmin();
        Exam source = exam(id);
        Exam root = source.getMakeupOf() == null ? source : exam(source.getMakeupOf());
        return summarize(root, rounds(root));
    }

    private List<Exam> rounds(Exam root) {
        List<Exam> all = new ArrayList<>();
        all.add(root);
        all.addAll(exams.findByMakeupOfAndPublishedVersionIdIsNotNullOrderByCreatedAtAsc(root.getId()));
        return all;
    }

    private Coverage summarize(Exam root, List<Exam> all) {
        if (!Exam.ENDED.equals(lifecycle.resolveLifecycle(root))) throw invalid("仅可汇总已结束且未取消的原考试");
        Set<String> passed = new HashSet<>();
        Set<String> valid = new HashSet<>();
        Set<String> attempted = new HashSet<>();
        List<Round> info = new ArrayList<>();
        boolean settled = true;
        for (Exam round : all) {
            String state = lifecycle.resolveLifecycle(round);
            info.add(new Round(round.getId(), round.getTitle(), state));
            if (Exam.CANCELLED.equals(state)) continue;
            if (round.isResultLocked()) {
                throw BusinessException.of(ErrorCode.REP_RESULT_LOCKED, "关联考试结果已锁定，暂时无法汇总", 409);
            }
            if (!Exam.ENDED.equals(state)) {
                settled = false;
                continue;
            }
            BigDecimal threshold = ExamScores.passingScore(snapshot(round));
            if (threshold == null) throw invalid("关联考试缺少发布时的及格分，无法判定达标情况");
            for (var row : assignments.summarize(round.getId(), round.getPublishedVersionId())) {
                String employeeId = row.getEmployeeId();
                if (row.getAttemptCount() > 0) attempted.add(employeeId);
                if (row.getBestScore() != null) {
                    valid.add(employeeId);
                    if (row.getBestScore().compareTo(threshold) >= 0) passed.add(employeeId);
                }
            }
        }
        List<ExamAssignment> roster = assignments.findByPublishedVersionId(root.getPublishedVersionId());
        Set<String> active = employees.activeIds(roster.stream().map(ExamAssignment::getEmployeeId).toList());
        var candidates = roster.stream().sorted(Comparator.comparing(ExamAssignment::getEmployeeNoSnapshot))
                .map(a -> {
                    String id = a.getEmployeeId();
                    String status = passed.contains(id) ? "已通过" : valid.contains(id) ? "未通过"
                            : attempted.contains(id) ? "无有效成绩" : "缺考";
                    return new Candidate(id, a.getEmployeeNoSnapshot(), a.getDisplayNameSnapshot(),
                            a.getDepartmentPathSnapshot(), status, active.contains(id), passed.contains(id));
                }).toList();
        int count = (int) candidates.stream().filter(Candidate::passed).count();
        return new Coverage(root.getId(), roster.size(), count, roster.size() - count, settled, info, candidates);
    }

    private Map<String, Object> snapshot(Exam exam) {
        if (exam.getPublishedVersionId() == null) throw invalid("缺少发布记录");
        return snapshots.findById(exam.getPublishedVersionId()).map(ExamPublishedVersion::getConfigJson)
                .map(JsonHelper::toMap).orElseThrow(() -> invalid("缺少发布记录"));
    }

    public record Reused(String versionId, String stem) {}

    // Run during both preflight and publication. Locking the original serializes sibling publications.
    List<Reused> check(Exam draft, List<String> selected, List<Map<String, Object>> lines,
                       boolean reuse, List<Map<String, Object>> issues) {
        if (draft.getMakeupOf() == null) return List.of();
        Exam root = exams.findLockedById(draft.getMakeupOf()).orElseThrow(() -> invalid("未找到原考试"));
        List<Exam> all = rounds(root);
        Set<String> eligible = summarize(root, all).eligible(true);
        if (!eligible.containsAll(selected)) {
            issues.add(Map.of("code", "EXM_INVALID_ASSIGNMENTS", "message", "名单中包含已达标或不属于原考试的员工，请重新选择"));
        }
        Set<String> seen = new HashSet<>();
        for (Exam round : all) {
            var config = snapshot(round);
            var policy = JsonHelper.toMap(JsonHelper.toJson(config.get("resultPolicy")));
            var flags = ExamResultVisibility.flags(policy, true, lifecycle.resolveLifecycle(round));
            seen.addAll(paper.disclosedVersions(round.getId(), ExamResultVisibility.flag(flags, "perItemReviewAllowed")));
        }
        if (seen.isEmpty()) return List.of();
        Set<String> logical = new HashSet<>(), contents = new HashSet<>();
        scan(seen, version -> {
            logical.add(version.getQuestionId());
            contents.add(contentKey(version));
        });
        Set<String> ids = new LinkedHashSet<>();
        for (var line : lines) ids.addAll(pool(line));
        Map<String, Reused> duplicates = new LinkedHashMap<>();
        scan(ids, version -> {
            if (logical.contains(version.getQuestionId()) || contents.contains(contentKey(version))) {
                duplicates.put(version.getId(), new Reused(version.getId(), version.getStem()));
            }
        });
        if (!reuse && !duplicates.isEmpty()) {
            for (var line : lines) {
                // For a fixed paper drawCount stays unchanged: removing a disclosed item must block publication.
                line.put("candidateVersionIds", pool(line).stream().filter(id -> !duplicates.containsKey(id)).toList());
            }
        }
        return duplicates.values().stream().sorted(Comparator.comparing(Reused::versionId)).toList();
    }

    void validateScores(String rootId, BigDecimal newMax, BigDecimal passing, List<Map<String, Object>> issues) {
        Exam root = exam(rootId);
        var originalRules = rules.findByPublishedVersionIdOrderByLineOrderAsc(root.getPublishedVersionId());
        BigDecimal max = originalRules.stream().map(r -> r.getScorePerQuestion().multiply(BigDecimal.valueOf(r.getDrawCount())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal threshold = ExamScores.passingScore(snapshot(root));
        if (passing == null || threshold == null || passing.compareTo(threshold) != 0 || max.compareTo(newMax) != 0) {
            issues.add(Map.of("code", "EXM_INVALID_PASSING_SCORE", "message", "补考满分和及格分应与原考试保持一致（满分 " +
                    max.toPlainString() + "，及格分 " + threshold + "）"));
        }
    }

    @SuppressWarnings("unchecked")
    private List<String> pool(Map<String, Object> line) {
        return (List<String>) line.get("candidateVersionIds");
    }

    private void scan(Set<String> versions, java.util.function.Consumer<ExamPaperItemRepository.Candidate> action) {
        var ids = new ArrayList<>(versions);
        for (int i = 0; i < ids.size(); i += 1000) {
            var batch = ids.subList(i, Math.min(i + 1000, ids.size()));
            var found = paper.candidates(batch);
            if (found.size() != batch.size()) throw invalid("试题版本记录不完整，无法验证补考重题");
            found.forEach(action);
        }
    }

    private String contentKey(ExamPaperItemRepository.Candidate version) {
        var options = JsonHelper.toMapList(version.getOptionsJson()).stream()
                .map(o -> normalize(String.valueOf(o.get("text")))).sorted().toList();
        return JsonHelper.toJson(List.of(version.getType(), normalize(version.getStem()), options));
    }

    private String normalize(String text) {
        return text.strip().replaceAll("(?U)\\s+", " ");
    }
}
