package com.examsystem.modules.exam;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.JsonHelper;
import com.examsystem.common.PaperHelper;
import com.examsystem.modules.exam.entity.Exam;
import com.examsystem.modules.exam.entity.ExamAnswer;
import com.examsystem.modules.exam.entity.ExamAttempt;
import com.examsystem.modules.exam.entity.ExamPaperItem;
import com.examsystem.modules.exam.entity.ExamRuleLine;
import com.examsystem.modules.exam.repository.ExamAnswerRepository;
import com.examsystem.modules.exam.repository.ExamPaperItemRepository;
import com.examsystem.modules.exam.repository.ExamRuleLineRepository;
import com.examsystem.modules.question.QuestionService;
import com.examsystem.security.SecurityUtils;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.util.ConcurrentLruCache;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

@Service
public class ExamPaperService {

    // Published pools are immutable. Share only the candidate IDs and rules, never an employee's draw.
    private final ConcurrentLruCache<String, List<DrawRule>> publishedRules =
            new ConcurrentLruCache<>(4, this::loadDrawRules);

    private final EntityManager entityManager;
    private final ExamRuleLineRepository ruleLineRepository;
    private final ExamPaperItemRepository paperItemRepository;
    private final ExamAnswerRepository answerRepository;
    private final QuestionService questionService;
    private final ExamLifecycleSupport lifecycleSupport;
    private final ExamAccess access;

    public ExamPaperService(
            EntityManager entityManager,
            ExamRuleLineRepository ruleLineRepository,
            ExamPaperItemRepository paperItemRepository,
            ExamAnswerRepository answerRepository,
            QuestionService questionService,
            ExamLifecycleSupport lifecycleSupport,
            ExamAccess access
    ) {
        this.entityManager = entityManager;
        this.ruleLineRepository = ruleLineRepository;
        this.paperItemRepository = paperItemRepository;
        this.answerRepository = answerRepository;
        this.questionService = questionService;
        this.lifecycleSupport = lifecycleSupport;
        this.access = access;
    }

    public Map<String, Object> getAttemptDetail(String attemptId) {
        ExamAttempt attempt = access.getAttempt(attemptId);
        SecurityUtils.requireOwner(attempt.getEmployeeId());
        Exam exam = access.getExam(attempt.getExamId());
        Instant now = Instant.now();
        String lifecycle = lifecycleSupport.resolveLifecycle(exam, now);

        Map<String, Object> dto = new HashMap<>();
        dto.put("attemptId", attempt.getId());
        dto.put("examId", attempt.getExamId());
        dto.put("attemptStatus", attempt.getAttemptStatus());
        dto.put("attemptNumber", attempt.getAttemptNumber());
        dto.put("timing", buildTiming(attempt, now));
        dto.put("lifecycle", lifecycle);
        dto.put("runStatus", exam.getRunStatus());
        dto.put("resultLocked", exam.isResultLocked());
        dto.put("inObservation", lifecycleSupport.isAttemptInObservation(attempt, now));
        dto.put("observationRemainingSeconds", lifecycleSupport.observationRemainingSeconds(attempt.getExpiresAt(), now));
        if (canReadLivePaper(attempt, exam)) {
            dto.put("confirmedAnswers", listConfirmedAnswers(attemptId));
        }
        return dto;
    }

    public Map<String, Object> getPaper(String attemptId) {
        ExamAttempt attempt = access.getAttempt(attemptId);
        SecurityUtils.requireOwner(attempt.getEmployeeId());
        if (!canReadLivePaper(attempt, access.getExam(attempt.getExamId()))) {
            throw BusinessException.of(ErrorCode.ANS_ATTEMPT_TERMINATED, "试卷已关闭，请通过成绩页查看复盘", 409);
        }
        return loadPaper(attemptId);
    }

    boolean canReadLivePaper(ExamAttempt attempt, Exam exam) {
        return ExamAttempt.IN_PROGRESS.equals(attempt.getAttemptStatus()) && !attempt.isVoided()
                && !Exam.CANCELLED.equals(exam.getLifecycle()) && !exam.isResultLocked();
    }

    private Map<String, Object> loadPaper(String attemptId) {
        return buildPaperFromItems(attemptId, paperItemRepository.findByExamAttemptIdOrderByItemOrderAsc(attemptId));
    }

    Map<String, Object> loadAdminPaper(String attemptId) {
        List<ExamPaperItem> items = paperItemRepository.findByExamAttemptIdOrderByItemOrderAsc(attemptId);
        var versions = questionService.requireVersions(items.stream()
                .map(ExamPaperItem::getQuestionVersionId).collect(Collectors.toSet()));
        Map<String, Object> paper = PaperHelper.buildPaper(attemptId, sources(items), versions);
        var answers = confirmedAnswersByItem(attemptId);
        @SuppressWarnings("unchecked")
        var rows = (List<Map<String, Object>>) paper.get("items");
        for (var row : rows) {
            var version = versions.get(row.get("questionVersionId"));
            row.put("employeeAnswer", answers.getOrDefault(row.get("itemId"), List.of()));
            row.put("standardAnswer", JsonHelper.toStringList(version.getStandardAnswer()));
        }
        return paper;
    }

    private Map<String, Object> buildPaperFromItems(String attemptId, List<ExamPaperItem> items) {
        return PaperHelper.buildPaper(attemptId, sources(items), questionService::requireVersions);
    }

    private List<PaperHelper.PaperItemSource> sources(List<ExamPaperItem> items) {
        return items.stream()
                .map(i -> new PaperHelper.PaperItemSource(i.getId(), i.getItemOrder(), i.getQuestionVersionId(), i.getScore()))
                .toList();
    }

    private record DrawRule(List<String> pool, int count, boolean all, BigDecimal score) {}

    private List<DrawRule> loadDrawRules(String publishedVersionId) {
        List<ExamRuleLine> ruleLines = ruleLineRepository
                .findByPublishedVersionIdOrderByLineOrderAsc(publishedVersionId);
        if (ruleLines.isEmpty()) {
            throw BusinessException.of(ErrorCode.EXM_SNAPSHOT_MISSING, "发布版本缺少组卷规则", 422);
        }

        return ruleLines.stream().map(ruleLine -> {
            Map<String, Object> filter = JsonHelper.toMap(ruleLine.getFilterJson());
            List<String> pool = ExamConfig.stringList(filter.get("candidateVersionIds"));
            boolean useEntireBank = "all".equals(filter.get("selection"));
            int drawCount = ruleLine.getDrawCount();
            if (drawCount <= 0 || pool.size() < drawCount || (useEntireBank && pool.size() != drawCount)) {
                throw BusinessException.of(ErrorCode.EXM_SNAPSHOT_MISSING, "发布题池不完整，请联系管理员核对", 422);
            }
            return new DrawRule(pool, drawCount, useEntireBank, ruleLine.getScorePerQuestion());
        }).toList();
    }

    List<ExamPaperItem> generatePaper(ExamAttempt attempt) {
        List<ExamPaperItem> paperItems = new ArrayList<>();
        int order = 1;
        for (DrawRule rule : publishedRules.get(attempt.getPublishedVersionId())) {
            List<String> drawn = rule.all() ? rule.pool() : shuffledDraw(rule.pool(), rule.count());
            for (String versionId : drawn) {
                ExamPaperItem item = new ExamPaperItem();
                item.setId(IdGenerator.newId("epi"));
                item.setExamAttemptId(attempt.getId());
                item.setItemOrder(order++);
                item.setQuestionVersionId(versionId);
                item.setScore(rule.score());
                paperItems.add(item);
            }
        }
        // Merging assigned IDs would look up every new paper item before inserting it.
        paperItems.forEach(entityManager::persist);
        return paperItems;
    }

    private List<String> shuffledDraw(List<String> pool, int drawCount) {
        List<String> shuffled = new ArrayList<>(pool);
        // Only the drawn prefix needs a uniform shuffle without replacement.
        for (int i = 0; i < drawCount; i++) {
            Collections.swap(shuffled, i, ThreadLocalRandom.current().nextInt(i, shuffled.size()));
        }
        return shuffled.subList(0, drawCount);
    }

    private Map<String, List<String>> confirmedAnswersByItem(String attemptId) {
        return answerRepository.findByExamAttemptId(attemptId).stream()
                .filter(answer -> ExamAnswer.SAVED.equals(answer.getSaveStatus()))
                .collect(Collectors.toMap(ExamAnswer::getPaperItemId, answer -> JsonHelper.toStringList(answer.getAnswerJson())));
    }

    private List<Map<String, Object>> listConfirmedAnswers(String attemptId) {
        return answerRepository.findByExamAttemptId(attemptId).stream()
                .filter(a -> ExamAnswer.SAVED.equals(a.getSaveStatus()))
                .map(a -> {
                    Map<String, Object> dto = new HashMap<>();
                    dto.put("itemId", a.getPaperItemId());
                    dto.put("answer", JsonHelper.toStringList(a.getAnswerJson()));
                    dto.put("confirmedVersion", a.getAnswerVersion());
                    dto.put("saveStatus", a.getSaveStatus());
                    return dto;
                }).toList();
    }

    Map<String, Object> buildStartResponse(ExamAttempt attempt) {
        return buildStartResponse(attempt, paperItemRepository.findByExamAttemptIdOrderByItemOrderAsc(attempt.getId()));
    }

    Map<String, Object> buildStartResponse(ExamAttempt attempt, List<ExamPaperItem> items) {
        Map<String, Object> response = new HashMap<>();
        response.put("attemptId", attempt.getId());
        response.put("attemptNumber", attempt.getAttemptNumber());
        response.put("attemptStatus", attempt.getAttemptStatus());
        response.put("runStatus", access.getExam(attempt.getExamId()).getRunStatus());
        if (ExamAttempt.IN_PROGRESS.equals(attempt.getAttemptStatus())) {
            response.put("paper", buildPaperFromItems(attempt.getId(), items));
        }
        response.put("timing", buildTiming(attempt, Instant.now()));
        return response;
    }

    private Map<String, Object> buildTiming(ExamAttempt attempt, Instant now) {
        Map<String, Object> timing = new HashMap<>();
        timing.put("startedAt", attempt.getStartedAt());
        timing.put("expiresAt", attempt.getExpiresAt());
        timing.put("remainingSeconds", lifecycleSupport.remainingSeconds(attempt.getExpiresAt(), now));
        timing.put("observationRemainingSeconds", lifecycleSupport.observationRemainingSeconds(attempt.getExpiresAt(), now));
        timing.put("serverNow", now);
        return timing;
    }
}
