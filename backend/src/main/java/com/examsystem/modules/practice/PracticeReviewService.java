package com.examsystem.modules.practice;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.JsonHelper;
import com.examsystem.common.PageDto;
import com.examsystem.modules.practice.dto.AnswerFeedback;
import com.examsystem.modules.practice.dto.PracticeSessionResponse;
import com.examsystem.modules.practice.dto.PracticeSessionResponse.Item;
import com.examsystem.modules.practice.dto.WrongBookItem;
import com.examsystem.modules.practice.entity.PracticeAnswer;
import com.examsystem.modules.practice.entity.PracticeSession;
import com.examsystem.modules.practice.entity.PracticeSessionItem;
import com.examsystem.modules.practice.entity.WrongBookEntry;
import com.examsystem.modules.practice.repository.PracticeAnswerRepository;
import com.examsystem.modules.practice.repository.PracticeSessionItemRepository;
import com.examsystem.modules.practice.repository.PracticeSessionRepository;
import com.examsystem.modules.practice.repository.WrongBookEntryRepository;
import com.examsystem.modules.question.QuestionService;
import com.examsystem.modules.question.entity.QuestionVersion;
import com.examsystem.security.SecurityUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
class PracticeReviewService {
    private final PracticeSessionRepository sessionRepository;
    private final PracticeSessionItemRepository sessionItemRepository;
    private final PracticeAnswerRepository answerRepository;
    private final WrongBookEntryRepository wrongBookRepository;
    private final QuestionService questionService;

    PracticeReviewService(
            PracticeSessionRepository sessionRepository,
            PracticeSessionItemRepository sessionItemRepository,
            PracticeAnswerRepository answerRepository,
            WrongBookEntryRepository wrongBookRepository,
            QuestionService questionService
    ) {
        this.sessionRepository = sessionRepository;
        this.sessionItemRepository = sessionItemRepository;
        this.answerRepository = answerRepository;
        this.wrongBookRepository = wrongBookRepository;
        this.questionService = questionService;
    }

    Optional<PracticeSessionResponse> getActiveSession() {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        return sessionRepository.findByEmployeeIdAndStatus(employeeId, PracticeSession.IN_PROGRESS).map(this::detail);
    }

    PracticeSessionResponse getSession(String id) {
        return detail(ownedSession(id));
    }

    PracticeSessionResponse getReview(String id) {
        PracticeSession session = ownedSession(id);
        if (PracticeSession.IN_PROGRESS.equals(session.getStatus())) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "练习尚未结束，无法复盘", 422);
        }
        return detail(session);
    }

    private PracticeSession ownedSession(String id) {
        PracticeSession session = sessionRepository.findById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "练习会话不存在", 404));
        SecurityUtils.requireOwner(session.getEmployeeId());
        return session;
    }

    PageDto<WrongBookItem> listWrongBook(String bankId, String categoryId, String knowledgePointId,
                                      boolean history, int page, int pageSize) {
        String employeeId = SecurityUtils.getCurrentEmployeeId();
        var result = wrongBookRepository.list(employeeId, bankId, categoryId, knowledgePointId,
                history, PageRequest.of(page - 1, pageSize));
        return new PageDto<>(result.getContent().stream().map(this::wrongBookToDto).toList(),
                result.getTotalElements(), page, pageSize);
    }

    PageDto<PracticeSessionResponse> listRecords(int page, int pageSize) {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        Page<PracticeSession> result = sessionRepository
                .findByEmployeeIdOrderByCreatedAtDesc(employeeId, PageRequest.of(page - 1, pageSize));
        return new PageDto<>(result.getContent().stream().map(session -> response(session, null)).toList(),
                result.getTotalElements(), page, pageSize);
    }

    PracticeSessionResponse detail(PracticeSession session) {
        return response(session, buildSessionItems(session.getId()));
    }

    private PracticeSessionResponse response(PracticeSession session, List<Item> items) {
        return new PracticeSessionResponse(session.getId(), session.getQuestionBankId(), session.getMode(),
                session.getStatus(), session.getQuestionCount(), session.getCurrentIndex(),
                session.getCreatedAt(), session.getFinishedAt(), items);
    }

    private List<Item> buildSessionItems(String sessionId) {
        List<PracticeSessionItem> items = sessionItemRepository.findByPracticeSessionIdOrderByItemOrderAsc(sessionId);
        Map<String, QuestionVersion> versions = questionService.requireVersions(items.stream()
                .map(PracticeSessionItem::getQuestionVersionId)
                .collect(Collectors.toCollection(LinkedHashSet::new)));
        Map<String, PracticeAnswer> answers = new HashMap<>();
        for (PracticeAnswer answer : answerRepository.findByPracticeSessionId(sessionId)) {
            answers.put(answer.getQuestionVersionId(), answer);
        }
        return items.stream().map(item -> {
            QuestionVersion version = versions.get(item.getQuestionVersionId());
            PracticeAnswer answer = answers.get(item.getQuestionVersionId());
            return new Item(item.getId(), item.getItemOrder(), item.getQuestionVersionId(), version.getType(),
                    version.getStem(), JsonHelper.toMapList(version.getOptionsJson()),
                    version.getCategoryNameSnapshot(), version.getKnowledgePointNameSnapshot(),
                    answer == null ? null : JsonHelper.toStringList(answer.getAnswerJson()),
                    answer == null ? null : feedback(version, answer.isCorrect()));
        }).toList();
    }

    static AnswerFeedback feedback(QuestionVersion version, boolean correct) {
        return new AnswerFeedback(correct, JsonHelper.toStringList(version.getStandardAnswer()),
                version.getExplanation(), correct ? "cleared" : "pending");
    }

    private WrongBookItem wrongBookToDto(WrongBookEntryRepository.WrongBookRow row) {
        WrongBookEntry entry = row.getEntry();
        return new WrongBookItem(entry.getId(), row.getVersionId(), entry.getStatus(), entry.getUpdatedAt(),
                entry.getQuestionId(), entry.getWrongCount(), entry.getReviewDueAt(), entry.getLastWrongAt(),
                row.getStem(), row.getQuestionType(), row.getCategoryName(), row.getKnowledgePointName(),
                row.getBankId(), !"active".equals(row.getQuestionStatus()));
    }
}
