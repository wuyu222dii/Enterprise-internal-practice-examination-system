package com.examsystem.modules.practice;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.JsonHelper;
import com.examsystem.modules.organization.repository.EmployeeRepository;
import com.examsystem.modules.practice.dto.AnswerFeedback;
import com.examsystem.modules.practice.dto.CreatePracticeSessionRequest;
import com.examsystem.modules.practice.dto.PracticeSessionResponse;
import com.examsystem.modules.practice.entity.PracticeAnswer;
import com.examsystem.modules.practice.entity.PracticeProgress;
import com.examsystem.modules.practice.entity.PracticeSession;
import com.examsystem.modules.practice.entity.PracticeSessionItem;
import com.examsystem.modules.practice.entity.WrongBookEntry;
import com.examsystem.modules.practice.repository.PracticeAnswerRepository;
import com.examsystem.modules.practice.repository.PracticeProgressRepository;
import com.examsystem.modules.practice.repository.PracticeSessionItemRepository;
import com.examsystem.modules.practice.repository.PracticeSessionItemRepository.Candidate;
import com.examsystem.modules.practice.repository.PracticeSessionRepository;
import com.examsystem.modules.practice.repository.WrongBookEntryRepository;
import com.examsystem.modules.question.QuestionService;
import com.examsystem.modules.question.entity.QuestionVersion;
import com.examsystem.modules.scoring.ScoringService;
import com.examsystem.security.SecurityUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Service
public class PracticeService {
    private final EmployeeRepository employees;
    private final PracticeSessionRepository sessionRepository;
    private final PracticeSessionItemRepository sessionItemRepository;
    private final PracticeAnswerRepository answerRepository;
    private final WrongBookEntryRepository wrongBookRepository;
    private final PracticeProgressRepository progressRepository;
    private final QuestionService questionService;
    private final ScoringService scoringService;
    private final PracticeQuestionSelector selector;
    private final PracticeReviewService reviews;

    PracticeService(
            EmployeeRepository employees,
            PracticeSessionRepository sessionRepository,
            PracticeSessionItemRepository sessionItemRepository,
            PracticeAnswerRepository answerRepository,
            WrongBookEntryRepository wrongBookRepository,
            PracticeProgressRepository progressRepository,
            QuestionService questionService,
            ScoringService scoringService,
            PracticeQuestionSelector selector,
            PracticeReviewService reviews
    ) {
        this.employees = employees;
        this.sessionRepository = sessionRepository;
        this.sessionItemRepository = sessionItemRepository;
        this.answerRepository = answerRepository;
        this.wrongBookRepository = wrongBookRepository;
        this.progressRepository = progressRepository;
        this.questionService = questionService;
        this.scoringService = scoringService;
        this.selector = selector;
        this.reviews = reviews;
    }

    @Transactional
    public PracticeSessionResponse createSession(CreatePracticeSessionRequest request) {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        employees.findLockedById(employeeId);
        sessionRepository.findByEmployeeIdAndStatus(employeeId, PracticeSession.IN_PROGRESS).ifPresent(s -> {
            throw BusinessException.of(ErrorCode.PRA_SESSION_ALREADY_ACTIVE, "已有进行中的练习", 409);
        });

        List<Candidate> selected = selector.selectQuestions(request, employeeId);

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
        return reviews.detail(session);
    }

    @Transactional
    public AnswerFeedback submitAnswer(String sessionId, String questionVersionId, List<String> answer) {
        PracticeSession session = lockOwnedSession(sessionId);
        PracticeAnswer previous = answerRepository
                .findByPracticeSessionIdAndQuestionVersionId(sessionId, questionVersionId).orElse(null);
        if (previous != null) {
            if (!answer.equals(JsonHelper.toStringList(previous.getAnswerJson()))) {
                throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "本题已提交，不能修改", 409);
            }
            QuestionVersion version = questionService.requireVersion(questionVersionId);
            return PracticeReviewService.feedback(version, previous.isCorrect());
        }
        if (!PracticeSession.IN_PROGRESS.equals(session.getStatus()) || !sessionItemRepository
                .existsByPracticeSessionIdAndItemOrderAndQuestionVersionId(
                        sessionId, session.getCurrentIndex() + 1, questionVersionId)) {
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
            session.setStatus(PracticeSession.FINISHED);
            session.setFinishedAt(Instant.now());
        }
        return PracticeReviewService.feedback(version, correct);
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
        if (!PracticeSession.FINISHED.equals(session.getStatus())) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "未答完请使用主动结束", 422);
        }
    }

    @Transactional
    public void abandonSession(String sessionId) {
        PracticeSession session = lockOwnedSession(sessionId);
        if (!PracticeSession.IN_PROGRESS.equals(session.getStatus())) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "练习已结束", 422);
        }
        session.setStatus("abandoned");
        session.setFinishedAt(Instant.now());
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
        WrongBookEntry entry = wrongBookRepository
                .findByEmployeeIdAndQuestionId(employeeId, version.getQuestionId()).orElse(null);
        if (correct) {
            if (entry != null) {
                entry.recordCorrect(Instant.now());
            }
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
}
