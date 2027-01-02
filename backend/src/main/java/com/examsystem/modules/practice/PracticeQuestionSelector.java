package com.examsystem.modules.practice;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.modules.practice.dto.CreatePracticeSessionRequest;
import com.examsystem.modules.practice.dto.PracticeBank;
import com.examsystem.modules.practice.entity.PracticeProgress;
import com.examsystem.modules.practice.repository.PracticeProgressRepository;
import com.examsystem.modules.practice.repository.PracticeSessionItemRepository;
import com.examsystem.modules.practice.repository.PracticeSessionItemRepository.Candidate;
import com.examsystem.modules.practice.repository.WrongBookEntryRepository;
import com.examsystem.modules.question.QuestionService;
import com.examsystem.modules.question.entity.Question;
import com.examsystem.modules.question.entity.QuestionBank;
import com.examsystem.modules.question.repository.QuestionBankRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
class PracticeQuestionSelector {
    private static final int MAX_QUESTIONS = 50;
    private static final Set<Integer> QUESTION_COUNTS = Set.of(10, 20, MAX_QUESTIONS);

    private final PracticeSessionItemRepository sessionItemRepository;
    private final WrongBookEntryRepository wrongBookRepository;
    private final PracticeProgressRepository progressRepository;
    private final QuestionBankRepository questionBankRepository;
    private final QuestionService questionService;

    PracticeQuestionSelector(
            PracticeSessionItemRepository sessionItemRepository,
            WrongBookEntryRepository wrongBookRepository,
            PracticeProgressRepository progressRepository,
            QuestionBankRepository questionBankRepository,
            QuestionService questionService
    ) {
        this.sessionItemRepository = sessionItemRepository;
        this.wrongBookRepository = wrongBookRepository;
        this.progressRepository = progressRepository;
        this.questionBankRepository = questionBankRepository;
        this.questionService = questionService;
    }

    List<PracticeBank> listBanks() {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        Map<String, PracticeProgress> progressByBank = progressRepository.findByEmployeeId(employeeId).stream()
                .collect(Collectors.toMap(PracticeProgress::getQuestionBankId, progress -> progress, (a, b) -> a));
        Map<String, Question> cursors = questionService.findQuestionsByIds(progressByBank.values().stream()
                .map(PracticeProgress::getLastQuestionId).filter(Objects::nonNull).toList());
        Set<String> pending = Set.copyOf(wrongBookRepository.pendingIds(employeeId));
        Map<String, List<Candidate>> byBank = sessionItemRepository.candidates(null).stream()
                .collect(Collectors.groupingBy(Candidate::getBankId));
        return questionBankRepository.findByPracticeEnabledTrueAndStatus("active").stream()
                .map(bank -> bankToDto(bank, progressByBank.get(bank.getId()),
                        byBank.getOrDefault(bank.getId(), List.of()), pending, cursors))
                .toList();
    }

    List<Map<String, Object>> listTaxonomy(String bankId, boolean wrongBook) {
        List<Map<String, Object>> categories = questionService.listPracticeTaxonomy(bankId);
        List<Candidate> pool = candidates(bankId, SecurityUtils.getCurrentEmployeeId(), wrongBook);
        Map<String, Long> counts = pool.stream()
                .collect(Collectors.groupingBy(Candidate::getCategoryId, Collectors.counting()));
        Map<String, Long> points = pool.stream().filter(c -> c.getKnowledgePointId() != null)
                .collect(Collectors.groupingBy(Candidate::getKnowledgePointId, Collectors.counting()));
        for (Map<String, Object> category : categories) {
            category.put("availableCount", counts.getOrDefault(category.get("id"), 0L));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> knowledgePoints = (List<Map<String, Object>>) category.get("knowledgePoints");
            for (Map<String, Object> point : knowledgePoints) {
                point.put("availableCount", points.getOrDefault(point.get("id"), 0L));
            }
            if (wrongBook) {
                category.put("knowledgePoints", knowledgePoints.stream()
                        .filter(point -> points.containsKey(point.get("id"))).toList());
            }
        }
        return wrongBook
                ? categories.stream().filter(category -> counts.containsKey(category.get("id"))).toList()
                : categories;
    }

    private List<Candidate> candidates(String bankId, String employeeId, boolean wrongBook) {
        List<Candidate> pool = new ArrayList<>(sessionItemRepository.candidates(bankId));
        if (wrongBook) {
            Set<String> pending = Set.copyOf(wrongBookRepository.pendingIds(employeeId));
            pool.removeIf(c -> !pending.contains(c.getQuestionId()));
        }
        return pool;
    }

    List<Candidate> selectQuestions(CreatePracticeSessionRequest request, String employeeId) {
        QuestionBank bank = questionService.requireActiveBank(request.questionBankId());
        if (!bank.isPracticeEnabled()) {
            throw BusinessException.of(ErrorCode.QST_BANK_DISABLED, "题库未开放练习", 422);
        }
        boolean wrongBook = "wrongBook".equals(request.mode());
        List<Candidate> pool = candidates(request.questionBankId(), employeeId, wrongBook);
        switch (request.mode()) {
            case "sequential" -> {
                return sequential(request, employeeId, pool);
            }
            case "review" -> {
                return dueQuestions(request.questionBankId(), employeeId, pool);
            }
            case "wrongBook", "targeted" -> filterScope(request.scope(), wrongBook, pool);
            case "random" -> {
                // All enabled questions are eligible.
            }
            default -> throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "未知练习模式", 422);
        }
        int count = request.questionCount() == null ? 0 : request.questionCount();
        boolean allWrong = wrongBook && count == pool.size() && count > 0 && count <= MAX_QUESTIONS;
        if ((!allWrong && !QUESTION_COUNTS.contains(count)) || count > pool.size()) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "题量不符合要求，当前可用 " + pool.size() + " 题", 422);
        }
        Collections.shuffle(pool);
        return pool.subList(0, count);
    }

    private List<Candidate> sequential(CreatePracticeSessionRequest request, String employeeId, List<Candidate> pool) {
        if (pool.isEmpty()) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "当前可用 0 题", 422);
        }
        PracticeProgress progress = progressRepository
                .findByEmployeeIdAndQuestionBankId(employeeId, request.questionBankId()).orElse(null);
        if (progress == null || progress.getLastQuestionId() == null) {
            return pool;
        }
        if (Boolean.TRUE.equals(request.restartRound())) {
            progress.setLastQuestionId(null);
            return pool;
        }
        // The cursor belongs to the logical question even if it has since been disabled.
        Question cursor = questionService.requireQuestion(progress.getLastQuestionId());
        pool.removeIf(candidate -> !afterCursor(candidate, cursor));
        if (pool.isEmpty()) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "本轮已完成，请确认重新开始", 422);
        }
        return pool;
    }

    private List<Candidate> dueQuestions(String bankId, String employeeId, List<Candidate> pool) {
        Map<String, Candidate> enabled = pool.stream()
                .collect(Collectors.toMap(Candidate::getQuestionId, item -> item));
        List<Candidate> due = wrongBookRepository.dueIds(employeeId, bankId, Instant.now())
                .stream().filter(enabled::containsKey).limit(MAX_QUESTIONS).map(enabled::get).toList();
        if (due.isEmpty()) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "当前没有到期的可复习题目", 422);
        }
        return due;
    }

    private void filterScope(CreatePracticeSessionRequest.Scope scope, boolean wrongBook, List<Candidate> pool) {
        String category = scope == null ? null : scope.categoryId();
        String point = scope == null ? null : scope.knowledgePointId();
        boolean hasCategory = category != null && !category.isBlank();
        boolean hasPoint = point != null && !point.isBlank();
        if (!wrongBook && !hasCategory && !hasPoint) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "请选择分类或知识点", 422);
        }
        if (hasCategory) {
            pool.removeIf(candidate -> !category.equals(candidate.getCategoryId()));
        }
        if (hasPoint) {
            pool.removeIf(candidate -> !point.equals(candidate.getKnowledgePointId()));
        }
    }

    private PracticeBank bankToDto(QuestionBank bank, PracticeProgress progress, List<Candidate> pool,
                                   Set<String> pending, Map<String, Question> cursors) {
        String last = progress == null ? null : progress.getLastQuestionId();
        boolean completed = false;
        if (last != null && !pool.isEmpty()) {
            Question cursor = cursors.get(last);
            if (cursor == null) {
                throw BusinessException.of(ErrorCode.NOT_FOUND, "题目不存在", 404);
            }
            completed = !afterCursor(pool.get(pool.size() - 1), cursor);
        }
        long wrong = pool.stream().filter(candidate -> pending.contains(candidate.getQuestionId())).count();
        return new PracticeBank(bank.getId(), bank.getName(), pool.size(), wrong, last, last != null, completed);
    }

    private boolean afterCursor(Candidate question, Question cursor) {
        int order = question.getCreatedAt().compareTo(cursor.getCreatedAt());
        return order > 0 || (order == 0 && question.getQuestionId().compareTo(cursor.getId()) > 0);
    }
}
