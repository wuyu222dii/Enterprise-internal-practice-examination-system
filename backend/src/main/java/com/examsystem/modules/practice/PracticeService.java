package com.examsystem.modules.practice;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.JsonHelper;
import com.examsystem.common.PageDto;
import com.examsystem.modules.practice.dto.CreatePracticeSessionRequest;
import com.examsystem.modules.practice.entity.PracticeAnswer;
import com.examsystem.modules.practice.entity.PracticeProgress;
import com.examsystem.modules.practice.entity.PracticeSession;
import com.examsystem.modules.practice.entity.PracticeSessionItem;
import com.examsystem.modules.practice.entity.WrongBookEntry;
import com.examsystem.modules.practice.repository.PracticeAnswerRepository;
import com.examsystem.modules.practice.repository.PracticeProgressRepository;
import com.examsystem.modules.practice.repository.PracticeSessionItemRepository;
import com.examsystem.modules.practice.repository.PracticeSessionRepository;
import com.examsystem.modules.practice.repository.WrongBookEntryRepository;
import com.examsystem.modules.organization.entity.Employee;
import com.examsystem.modules.practice.repository.PracticeSessionItemRepository.Candidate;
import com.examsystem.modules.question.QuestionService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import com.examsystem.modules.question.entity.Question;
import com.examsystem.modules.question.entity.QuestionBank;
import com.examsystem.modules.question.entity.QuestionVersion;
import com.examsystem.modules.question.repository.QuestionBankRepository;
import com.examsystem.modules.scoring.ScoringService;
import com.examsystem.security.SecurityUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class PracticeService {

    @PersistenceContext
    private EntityManager entityManager;

    private final PracticeSessionRepository sessionRepository;
    private final PracticeSessionItemRepository sessionItemRepository;
    private final PracticeAnswerRepository answerRepository;
    private final WrongBookEntryRepository wrongBookRepository;
    private final PracticeProgressRepository progressRepository;
    private final QuestionBankRepository questionBankRepository;
    private final QuestionService questionService;
    private final ScoringService scoringService;

    public PracticeService(
            PracticeSessionRepository sessionRepository,
            PracticeSessionItemRepository sessionItemRepository,
            PracticeAnswerRepository answerRepository,
            WrongBookEntryRepository wrongBookRepository,
            PracticeProgressRepository progressRepository,
            QuestionBankRepository questionBankRepository,
            QuestionService questionService,
            ScoringService scoringService
    ) {
        this.sessionRepository = sessionRepository;
        this.sessionItemRepository = sessionItemRepository;
        this.answerRepository = answerRepository;
        this.wrongBookRepository = wrongBookRepository;
        this.progressRepository = progressRepository;
        this.questionBankRepository = questionBankRepository;
        this.questionService = questionService;
        this.scoringService = scoringService;
    }

    public List<Map<String, Object>> listBanks() {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        Map<String, PracticeProgress> progressByBank = progressRepository.findByEmployeeId(employeeId).stream()
                .collect(Collectors.toMap(PracticeProgress::getQuestionBankId, progress -> progress, (a, b) -> a));
        Set<String> pending = Set.copyOf(wrongBookRepository.pendingIds(employeeId));
        Map<String, List<Candidate>> byBank = sessionItemRepository.candidates(null).stream()
                .collect(Collectors.groupingBy(Candidate::getBankId));
        return questionBankRepository.findByPracticeEnabledTrueAndStatus("active").stream()
                .map(bank -> bankToDto(bank, progressByBank.get(bank.getId()), byBank.getOrDefault(bank.getId(), List.of()), pending))
                .toList();
    }

    public List<Map<String, Object>> listTaxonomy(String bankId, boolean wrongBook) {
        List<Map<String, Object>> categories = questionService.listPracticeTaxonomy(bankId);
        List<Candidate> pool = candidates(bankId, SecurityUtils.getCurrentEmployeeId(), wrongBook);
        Map<String, Long> counts = pool.stream().collect(Collectors.groupingBy(Candidate::getCategoryId, Collectors.counting()));
        Map<String, Long> points = pool.stream().filter(c -> c.getKnowledgePointId() != null)
                .collect(Collectors.groupingBy(Candidate::getKnowledgePointId, Collectors.counting()));
        for (Map<String, Object> category : categories) {
            category.put("availableCount", counts.getOrDefault(category.get("id"), 0L));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> knowledgePoints = (List<Map<String, Object>>) category.get("knowledgePoints");
            for (Map<String, Object> point : knowledgePoints) {
                point.put("availableCount", points.getOrDefault(point.get("id"), 0L));
            }
            if (wrongBook) category.put("knowledgePoints", knowledgePoints.stream()
                    .filter(point -> points.containsKey(point.get("id"))).toList());
        }
        if (wrongBook) categories.removeIf(category -> !counts.containsKey(category.get("id")));
        return categories;
    }

    public Map<String, Object> getActiveSession() {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        return sessionRepository.findByEmployeeIdAndStatus(employeeId, "in_progress")
                .map(this::sessionToDto)
                .orElse(Collections.emptyMap());
    }

    @Transactional
    public Map<String, Object> createSession(CreatePracticeSessionRequest request) {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        entityManager.find(Employee.class, employeeId, LockModeType.PESSIMISTIC_WRITE);
        sessionRepository.findByEmployeeIdAndStatus(employeeId, "in_progress").ifPresent(s -> {
            throw BusinessException.of(ErrorCode.PRA_SESSION_ALREADY_ACTIVE, "已有进行中的练习", 409);
        });

        QuestionBank bank = questionService.requireActiveBank(request.questionBankId());
        if (!bank.isPracticeEnabled()) {
            throw BusinessException.of(ErrorCode.QST_BANK_DISABLED, "题库未开放练习", 422);
        }

        List<Candidate> selected = selectQuestions(request, employeeId);

        PracticeSession session = new PracticeSession();
        session.setId(IdGenerator.newId("prs"));
        session.setEmployeeId(employeeId);
        session.setQuestionBankId(request.questionBankId());
        session.setMode(request.mode());
        session.setQuestionCount(selected.size());
        sessionRepository.save(session);

        List<PracticeSessionItem> items = new ArrayList<>(selected.size());
        int order = 1;
        for (Candidate version : selected) {
            PracticeSessionItem item = new PracticeSessionItem();
            item.setId(IdGenerator.newId("psi"));
            item.setPracticeSessionId(session.getId());
            item.setItemOrder(order++);
            item.setQuestionVersionId(version.getVersionId());
            items.add(item);
        }
        sessionItemRepository.saveAll(items);
        return sessionToDto(session);
    }

    public Map<String, Object> getSession(String id) {
        PracticeSession session = getSessionEntity(id);
        SecurityUtils.requireOwner(session.getEmployeeId());
        return sessionToDto(session);
    }

    public Map<String, Object> getReview(String id) {
        PracticeSession session = getSessionEntity(id);
        SecurityUtils.requireOwner(session.getEmployeeId());
        if ("in_progress".equals(session.getStatus())) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "练习尚未结束，无法复盘", 422);
        }
        return sessionToDto(session);
    }

    @Transactional
    public Map<String, Object> submitAnswer(String sessionId, String questionVersionId, List<String> answer) {
        PracticeSession session = lockOwnedSession(sessionId);
        PracticeAnswer previous = answerRepository
                .findByPracticeSessionIdAndQuestionVersionId(sessionId, questionVersionId).orElse(null);
        if (previous != null) {
            if (!answer.equals(JsonHelper.toStringList(previous.getAnswerJson()))) {
                throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "本题已提交，不能修改", 409);
            }
            return feedback(questionService.requireVersion(questionVersionId), previous.isCorrect());
        }
        if (!"in_progress".equals(session.getStatus()) || !sessionItemRepository
                .existsByPracticeSessionIdAndItemOrderAndQuestionVersionId(sessionId, session.getCurrentIndex() + 1, questionVersionId)) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "请提交当前练习的下一道未答题", 422);
        }
        QuestionVersion version = questionService.requireVersion(questionVersionId);
        boolean correct = scoringService.isCorrect(version, answer);
        PracticeAnswer submitted = new PracticeAnswer();
        submitted.setId(IdGenerator.newId("pa"));
        submitted.setPracticeSessionId(sessionId);
        submitted.setQuestionVersionId(questionVersionId);
        submitted.setAnswerJson(JsonHelper.toJson(answer));
        submitted.setCorrect(correct);
        answerRepository.save(submitted);
        updateWrongBook(session.getEmployeeId(), version, correct);
        if ("sequential".equals(session.getMode())) {
            updateSequentialProgress(session, version.getQuestionId());
        }
        session.setCurrentIndex(session.getCurrentIndex() + 1);
        if (session.getCurrentIndex() == session.getQuestionCount()) {
            session.setStatus("finished");
            session.setFinishedAt(Instant.now());
        }
        return feedback(version, correct);
    }

    private Map<String, Object> feedback(QuestionVersion version, boolean correct) {
        Map<String, Object> result = new HashMap<>();
        result.put("isCorrect", correct);
        result.put("standardAnswer", JsonHelper.toStringList(version.getStandardAnswer()));
        result.put("explanation", version.getExplanation());
        result.put("wrongBookStatus", correct ? "cleared" : "pending");
        return result;
    }

    private PracticeSession lockOwnedSession(String id) {
        PracticeSession session = sessionRepository.findLockedById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "练习会话不存在", 404));
        if (!session.getEmployeeId().equals(SecurityUtils.getCurrentEmployeeId())) {
            throw BusinessException.of(ErrorCode.SEC_FORBIDDEN, "仅可操作本人练习", 403);
        }
        return session;
    }

    @Transactional
    public void finishSession(String sessionId) {
        PracticeSession session = lockOwnedSession(sessionId);
        if (!"finished".equals(session.getStatus())) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "未答完请使用主动结束", 422);
        }
    }

    @Transactional
    public void abandonSession(String sessionId) {
        PracticeSession session = lockOwnedSession(sessionId);
        if (!"in_progress".equals(session.getStatus())) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "练习已结束", 422);
        }
        session.setStatus("abandoned");
        session.setFinishedAt(Instant.now());
    }

    public PageDto<Map<String, Object>> listWrongBook(String bankId, String categoryId, String knowledgePointId,
                                                      boolean history, int page, int pageSize) {
        String employeeId = SecurityUtils.getCurrentEmployeeId();
        var result = wrongBookRepository.list(employeeId, bankId, categoryId, knowledgePointId, history, PageRequest.of(page - 1, pageSize));
        return new PageDto<>(result.getContent().stream().map(this::wrongBookToDto).toList(),
                result.getTotalElements(), page, pageSize);
    }

    public PageDto<Map<String, Object>> listRecords(int page, int pageSize) {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        Page<PracticeSession> result = sessionRepository
                .findByEmployeeIdOrderByCreatedAtDesc(employeeId, PageRequest.of(page - 1, pageSize));
        return new PageDto<>(result.getContent().stream().map(this::sessionSummary).toList(),
                result.getTotalElements(), page, pageSize);
    }

    private List<Candidate> candidates(String bankId, String employeeId, boolean wrongBook) {
        List<Candidate> pool = new ArrayList<>(sessionItemRepository.candidates(bankId));
        if (wrongBook) {
            Set<String> pending = Set.copyOf(wrongBookRepository.pendingIds(employeeId));
            pool.removeIf(c -> !pending.contains(c.getQuestionId()));
        }
        return pool;
    }

    private List<Candidate> selectQuestions(CreatePracticeSessionRequest request, String employeeId) {
        boolean wrongBook = "wrongBook".equals(request.mode());
        List<Candidate> pool = candidates(request.questionBankId(), employeeId, wrongBook);
        switch (request.mode()) {
            case "sequential" -> {
                if (pool.isEmpty()) throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "当前可用 0 题", 422);
                PracticeProgress progress = progressRepository.findByEmployeeIdAndQuestionBankId(employeeId, request.questionBankId())
                        .orElse(null);
                if (progress == null || progress.getLastQuestionId() == null) return pool;
                if (Boolean.TRUE.equals(request.restartRound())) {
                    progress.setLastQuestionId(null);
                    return pool;
                }
                // The cursor belongs to the logical question even when that question has since been disabled.
                Question cursor = questionService.requireQuestion(progress.getLastQuestionId());
                pool.removeIf(c -> !afterCursor(c, cursor));
                if (pool.isEmpty()) throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "本轮已完成，请确认重新开始", 422);
                return pool;
            }
            case "review" -> {
                Map<String, Candidate> enabled = pool.stream()
                        .collect(Collectors.toMap(Candidate::getQuestionId, item -> item));
                List<Candidate> due = wrongBookRepository.dueIds(employeeId, request.questionBankId(), Instant.now())
                        .stream().filter(enabled::containsKey).limit(50).map(enabled::get).toList();
                if (due.isEmpty()) throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "当前没有到期的可复习题目", 422);
                return due;
            }
            case "wrongBook", "targeted" -> {
                String category = request.scope() == null ? null : request.scope().categoryId();
                String point = request.scope() == null ? null : request.scope().knowledgePointId();
                if (!wrongBook && (category == null || category.isBlank()) && (point == null || point.isBlank())) {
                    throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "请选择分类或知识点", 422);
                }
                if (category != null && !category.isBlank()) pool.removeIf(c -> !category.equals(c.getCategoryId()));
                if (point != null && !point.isBlank()) pool.removeIf(c -> !point.equals(c.getKnowledgePointId()));
            }
            case "random" -> { }
            default -> throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "未知练习模式", 422);
        }
        int count = request.questionCount() == null ? 0 : request.questionCount();
        boolean allWrong = wrongBook && count == pool.size() && count > 0 && count <= 50;
        if ((!allWrong && !List.of(10, 20, 50).contains(count)) || count > pool.size()) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "题量不符合要求，当前可用 " + pool.size() + " 题", 422);
        }
        Collections.shuffle(pool);
        return pool.subList(0, count);
    }

    private PracticeSession getSessionEntity(String id) {
        return sessionRepository.findById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "练习会话不存在", 404));
    }

    private Map<String, Object> bankToDto(QuestionBank bank, PracticeProgress progress, List<Candidate> pool, Set<String> pending) {
        Map<String, Object> dto = new HashMap<>();
        dto.put("id", bank.getId());
        dto.put("name", bank.getName());
        dto.put("availableCount", pool.size());
        dto.put("wrongBookCount", pool.stream().filter(c -> pending.contains(c.getQuestionId())).count());
        String last = progress == null ? null : progress.getLastQuestionId();
        dto.put("sequentialLastQuestionId", last);
        dto.put("sequentialRestartAvailable", last != null);
        dto.put("roundCompleted", last != null && !pool.isEmpty()
                && !afterCursor(pool.get(pool.size() - 1), questionService.requireQuestion(last)));
        return dto;
    }

    private boolean afterCursor(Candidate question, Question cursor) {
        int order = question.getCreatedAt().compareTo(cursor.getCreatedAt());
        return order > 0 || (order == 0 && question.getQuestionId().compareTo(cursor.getId()) > 0);
    }

    private void updateSequentialProgress(PracticeSession session, String questionId) {
        PracticeProgress progress = progressRepository
                .findByEmployeeIdAndQuestionBankId(session.getEmployeeId(), session.getQuestionBankId())
                .orElseGet(() -> {
                    PracticeProgress created = new PracticeProgress();
                    created.setId(IdGenerator.newId("prp"));
                    created.setEmployeeId(session.getEmployeeId());
                    created.setQuestionBankId(session.getQuestionBankId());
                    return created;
                });
        progress.setLastQuestionId(questionId);
        progressRepository.save(progress);
    }

    private void updateWrongBook(String employeeId, QuestionVersion version, boolean correct) {
        WrongBookEntry entry = wrongBookRepository.findByEmployeeIdAndQuestionId(employeeId, version.getQuestionId()).orElse(null);
        if (correct) {
            if (entry != null) entry.recordCorrect(Instant.now());
            return;
        }
        if (entry == null) {
            entry = new WrongBookEntry();
            entry.setId(IdGenerator.newId("wb"));
            entry.setEmployeeId(employeeId);
            entry.setQuestionId(version.getQuestionId());
        }
        entry.setQuestionVersionId(version.getId());
        entry.recordMistake(Instant.now());
        wrongBookRepository.save(entry);
    }

    private Map<String, Object> sessionToDto(PracticeSession session) {
        Map<String, Object> dto = sessionSummary(session);
        dto.put("items", buildSessionItems(session.getId()));
        return dto;
    }

    private Map<String, Object> sessionSummary(PracticeSession session) {
        Map<String, Object> dto = new HashMap<>();
        dto.put("id", session.getId());
        dto.put("questionBankId", session.getQuestionBankId());
        dto.put("mode", session.getMode());
        dto.put("status", session.getStatus());
        dto.put("questionCount", session.getQuestionCount());
        dto.put("currentIndex", session.getCurrentIndex());
        dto.put("createdAt", session.getCreatedAt());
        dto.put("finishedAt", session.getFinishedAt());
        return dto;
    }

    private List<Map<String, Object>> buildSessionItems(String sessionId) {
        List<PracticeSessionItem> items = sessionItemRepository.findByPracticeSessionIdOrderByItemOrderAsc(sessionId);
        Map<String, QuestionVersion> versions = questionService.requireVersions(items.stream()
                .map(PracticeSessionItem::getQuestionVersionId)
                .collect(Collectors.toCollection(LinkedHashSet::new)));
        Map<String, PracticeAnswer> answers = new HashMap<>();
        for (PracticeAnswer answer : answerRepository.findByPracticeSessionId(sessionId)) {
            answers.put(answer.getQuestionVersionId(), answer);
        }
        return items.stream()
                .map(item -> {
                    QuestionVersion version = versions.get(item.getQuestionVersionId());
                    PracticeAnswer answer = answers.get(item.getQuestionVersionId());
                    Map<String, Object> itemDto = new HashMap<>();
                    itemDto.put("itemId", item.getId());
                    itemDto.put("order", item.getItemOrder());
                    itemDto.put("questionVersionId", item.getQuestionVersionId());
                    itemDto.put("type", version.getType());
                    itemDto.put("stem", version.getStem());
                    itemDto.put("options", JsonHelper.toMapList(version.getOptionsJson()));
                    itemDto.put("categoryName", version.getCategoryNameSnapshot());
                    itemDto.put("knowledgePointName", version.getKnowledgePointNameSnapshot());
                    if (answer != null) {
                        itemDto.put("userAnswer", JsonHelper.toStringList(answer.getAnswerJson()));
                        itemDto.putAll(feedback(version, answer.isCorrect()));
                    }
                    return itemDto;
                }).toList();
    }

    private Map<String, Object> wrongBookToDto(WrongBookEntryRepository.WrongBookRow row) {
        WrongBookEntry entry = row.getEntry();
        Map<String, Object> dto = new HashMap<>();
        dto.put("id", entry.getId());
        dto.put("questionVersionId", row.getVersionId());
        dto.put("status", entry.getStatus());
        dto.put("updatedAt", entry.getUpdatedAt());
        dto.put("questionId", entry.getQuestionId());
        dto.put("wrongCount", entry.getWrongCount());
        dto.put("reviewDueAt", entry.getReviewDueAt());
        dto.put("lastWrongAt", entry.getLastWrongAt());
        dto.put("stem", row.getStem());
        dto.put("type", row.getQuestionType());
        dto.put("categoryName", row.getCategoryName());
        dto.put("knowledgePointName", row.getKnowledgePointName());
        dto.put("questionBankId", row.getBankId());
        dto.put("disabled", !"active".equals(row.getQuestionStatus()));
        return dto;
    }
}
