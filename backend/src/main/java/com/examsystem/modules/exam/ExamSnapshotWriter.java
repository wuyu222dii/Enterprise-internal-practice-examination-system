package com.examsystem.modules.exam;

import com.examsystem.common.IdGenerator;
import com.examsystem.common.JsonHelper;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAssignment;
import com.examsystem.modules.exam.entity.ExamPublishedVersion;
import com.examsystem.modules.exam.entity.ExamRuleLine;
import com.examsystem.modules.exam.repository.ExamAssignmentRepository;
import com.examsystem.modules.exam.repository.ExamPublishedVersionRepository;
import com.examsystem.modules.exam.repository.ExamRuleLineRepository;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Repository
class ExamSnapshotWriter {

    private final EntityManager entityManager;
    private final ExamPublishedVersionRepository publishedVersionRepository;
    private final ExamRuleLineRepository ruleLineRepository;
    private final ExamAssignmentRepository assignmentRepository;

    ExamSnapshotWriter(
            EntityManager entityManager,
            ExamPublishedVersionRepository publishedVersionRepository,
            ExamRuleLineRepository ruleLineRepository,
            ExamAssignmentRepository assignmentRepository
    ) {
        this.entityManager = entityManager;
        this.publishedVersionRepository = publishedVersionRepository;
        this.ruleLineRepository = ruleLineRepository;
        this.assignmentRepository = assignmentRepository;
    }

    ExamPublishedVersion freeze(Exam exam, Map<String, Object> config, List<Map<String, Object>> ruleLines,
                                List<ExamRoster.Member> assignees) {
        ExamPublishedVersion version = freezeVersion(exam, config, ExamConfig.section(config, "rules"));
        freezeRules(version, ruleLines);
        saveAssignmentBatch(version.getId(), assignees);
        return version;
    }

    private ExamPublishedVersion freezeVersion(Exam exam, Map<String, Object> config, Map<String, Object> rules) {
        String id = exam.getId();
        int durationMinutes = ExamConfig.intValue(rules.get("durationMinutes"), 60);
        int maxAttempts = ExamConfig.intValue(rules.get("maxAttempts"), 1);
        BigDecimal passingScore = ExamConfig.decimalValue(rules.get("passingScore"), BigDecimal.ZERO);

        int versionNo = publishedVersionRepository.findTopByExamIdOrderByVersionNoDesc(id)
                .map(v -> v.getVersionNo() + 1).orElse(1);

        Map<String, Object> publishConfig = new LinkedHashMap<>();
        publishConfig.put("title", exam.getTitle());
        publishConfig.put("description", exam.getDescription());
        publishConfig.put("openStartAt", exam.getOpenStartAt().toString());
        publishConfig.put("stopAttemptAt", exam.getStopAttemptAt().toString());
        publishConfig.put("durationMinutes", durationMinutes);
        publishConfig.put("maxAttempts", maxAttempts);
        publishConfig.put("passingScore", passingScore);
        if (config.containsKey("resultPolicy")) {
            publishConfig.put("resultPolicy", config.get("resultPolicy"));
        }

        ExamPublishedVersion version = new ExamPublishedVersion();
        version.setId(IdGenerator.newId("epv"));
        version.setExamId(id);
        version.setVersionNo(versionNo);
        version.setConfigJson(JsonHelper.toJson(publishConfig));
        version.setPublishedAt(Instant.now());
        publishedVersionRepository.save(version);
        return version;
    }

    private void freezeRules(ExamPublishedVersion version, List<Map<String, Object>> ruleLines) {
        List<ExamRuleLine> ruleLineEntities = new ArrayList<>(ruleLines.size());
        int lineOrder = 1;
        for (Map<String, Object> line : ruleLines) {
            ExamRuleLine ruleLine = new ExamRuleLine();
            ruleLine.setId(IdGenerator.newId("erl"));
            ruleLine.setPublishedVersionId(version.getId());
            ruleLine.setLineOrder(lineOrder++);
            ruleLine.setFilterJson(JsonHelper.toJson(line));
            ruleLine.setDrawCount(ExamConfig.intValue(line.get("drawCount"), 1));
            ruleLine.setScorePerQuestion(ExamConfig.decimalValue(line.get("scorePerQuestion"), BigDecimal.ONE));
            ruleLineEntities.add(ruleLine);
        }
        ruleLineRepository.saveAll(ruleLineEntities);
    }

    private void saveAssignmentBatch(String publishedVersionId, List<ExamRoster.Member> employees) {
        for (var member : employees) {
            ExamAssignment assignment = new ExamAssignment();
            assignment.setId(IdGenerator.newId("asg"));
            assignment.setPublishedVersionId(publishedVersionId);
            assignment.setEmployeeId(member.employeeId());
            assignment.setEmployeeNoSnapshot(member.employeeNo());
            assignment.setDisplayNameSnapshot(member.displayName());
            assignment.setDepartmentPathSnapshot(member.departmentPath());
            entityManager.persist(assignment);
        }
        assignmentRepository.flush();
    }
}
