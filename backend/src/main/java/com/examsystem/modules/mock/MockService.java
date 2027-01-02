package com.examsystem.modules.mock;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.IdempotencyService;
import com.examsystem.common.JsonHelper;
import com.examsystem.common.PaperHelper;
import com.examsystem.modules.mock.dto.CreateMockAttemptRequest;
import com.examsystem.modules.mock.dto.MockAttemptSummary;
import com.examsystem.modules.mock.dto.MockAttemptSummary.ConfirmedAnswer;
import com.examsystem.modules.mock.dto.MockAttemptSummary.Created;
import com.examsystem.modules.mock.dto.MockAttemptSummary.Detail;
import com.examsystem.modules.mock.dto.MockAttemptSummary.Timing;
import com.examsystem.modules.mock.dto.MockBank;
import com.examsystem.modules.mock.dto.SaveAnswerRequest;
import com.examsystem.modules.mock.dto.SaveAnswerResponse;
import com.examsystem.modules.mock.entity.MockAnswer;
import com.examsystem.modules.mock.entity.MockAttempt;
import com.examsystem.modules.mock.entity.MockPaperItem;
import com.examsystem.modules.mock.repository.MockAnswerRepository;
import com.examsystem.modules.mock.repository.MockAttemptRepository;
import com.examsystem.modules.mock.repository.MockPaperItemRepository;
import com.examsystem.modules.organization.repository.EmployeeRepository;
import com.examsystem.modules.question.QuestionService;
import com.examsystem.modules.question.entity.QuestionBank;
import com.examsystem.modules.question.entity.QuestionVersion;
import com.examsystem.modules.question.repository.QuestionBankRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Service
public class MockService {
    private static final Set<Integer> QUESTION_COUNTS = Set.of(10, 20, 50);

    private final EmployeeRepository employees;
    private final IdempotencyService idempotencyService;
    private final MockAttemptRepository attemptRepository;
    private final MockPaperItemRepository paperItemRepository;
    private final MockAnswerRepository answerRepository;
    private final QuestionBankRepository questionBankRepository;
    private final QuestionService questionService;
    private final MockSubmissionService submissions;

    MockService(
            EmployeeRepository employees,
            IdempotencyService idempotencyService,
            MockAttemptRepository attemptRepository,
            MockPaperItemRepository paperItemRepository,
            MockAnswerRepository answerRepository,
            QuestionBankRepository questionBankRepository,
            QuestionService questionService,
            MockSubmissionService submissions
    ) {
        this.employees = employees;
        this.idempotencyService = idempotencyService;
        this.attemptRepository = attemptRepository;
        this.paperItemRepository = paperItemRepository;
        this.answerRepository = answerRepository;
        this.questionBankRepository = questionBankRepository;
        this.questionService = questionService;
        this.submissions = submissions;
    }

    public List<MockBank> listBanks() {
        return questionBankRepository.findByMockEnabledTrueAndStatus("active").stream()
                .map(bank -> new MockBank(bank.getId(), bank.getName(),
                        questionService.findActiveVersionIdsByBank(bank.getId(), null).size())).toList();
    }

    @Transactional
    public Optional<Detail> getActiveAttempt() {
        String employeeId = SecurityUtils.requirePrincipal().getEmployeeId();
        return currentAttempt(employeeId).map(this::detail);
    }

    private Optional<MockAttempt> currentAttempt(String employeeId) {
        return attemptRepository.findLockedByEmployeeIdAndStatus(employeeId, MockAttempt.IN_PROGRESS)
                .filter(attempt -> {
                    submissions.finishIfExpired(attempt);
                    return MockAttempt.IN_PROGRESS.equals(attempt.getStatus());
                });
    }

    @Transactional
    public Created createAttempt(CreateMockAttemptRequest request, String key) {
        String employeeId = SecurityUtils.getCurrentEmployeeId();
        employees.findLockedById(employeeId);
        String scope = "mock:create:" + employeeId;
        String previous = idempotencyService.find(key, scope, String.class).orElse(null);
        if (previous != null) {
            MockAttempt original = getAttemptEntity(previous);
            SecurityUtils.requireOwner(original.getEmployeeId());
            return new Created(previous, paper(previous), null, null, detail(original));
        }
        if (currentAttempt(employeeId).isPresent()) {
            throw BusinessException.of(ErrorCode.SIM_ATTEMPT_ALREADY_ACTIVE, "已有进行中的模拟", 409);
        }

        List<String> drawnIds = drawQuestions(request);
        Map<String, QuestionVersion> drawn = questionService.requireVersions(new LinkedHashSet<>(drawnIds));
        MockAttempt attempt = startAttempt(request, employeeId);
        List<MockPaperItem> paperItems = new ArrayList<>(drawnIds.size());
        int order = 1;
        for (String versionId : drawnIds) {
            QuestionVersion version = drawn.get(versionId);
            MockPaperItem item = new MockPaperItem();
            item.setId(IdGenerator.newId("mpi"));
            item.setMockAttemptId(attempt.getId());
            item.setItemOrder(order++);
            item.setQuestionVersionId(version.getId());
            item.setScore(version.getDefaultScore());
            paperItems.add(item);
        }
        paperItemRepository.saveAll(paperItems);

        idempotencyService.store(key, scope, attempt.getId());
        Map<String, Object> paper = PaperHelper.buildPaper(attempt.getId(), sources(paperItems), drawn);
        return new Created(attempt.getId(), paper, attempt.getStatus(), timing(attempt), null);
    }

    private List<String> drawQuestions(CreateMockAttemptRequest request) {
        QuestionBank bank = questionService.requireActiveBank(request.questionBankId());
        if (!bank.isMockEnabled()) {
            throw BusinessException.of(ErrorCode.QST_BANK_DISABLED, "题库未开放模拟", 422);
        }

        // Draw from candidate ids and hydrate only the drawn versions.
        List<String> candidateIds = new ArrayList<>(
                questionService.findActiveVersionIdsByBank(request.questionBankId(), null));
        if (!QUESTION_COUNTS.contains(request.questionCount()) || request.questionCount() > candidateIds.size()) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR,
                    "模拟题量须为 10、20 或 50，当前可用 " + candidateIds.size() + " 题", 422);
        }
        Collections.shuffle(candidateIds);
        return candidateIds.subList(0, request.questionCount());
    }

    private MockAttempt startAttempt(CreateMockAttemptRequest request, String employeeId) {
        Instant now = Instant.now();
        MockAttempt attempt = new MockAttempt();
        attempt.setId(IdGenerator.newId("mka"));
        attempt.setEmployeeId(employeeId);
        attempt.setQuestionBankId(request.questionBankId());
        attempt.setQuestionCount(request.questionCount());
        attempt.setDurationMinutes(request.durationMinutes());
        attempt.setStartedAt(now);
        attempt.setExpiresAt(now.plus(Duration.ofMinutes(request.durationMinutes())));
        attemptRepository.save(attempt);
        return attempt;
    }

    @Transactional
    public Detail getAttempt(String id) {
        MockAttempt attempt = submissions.lockOwnedAttempt(id);
        submissions.finishIfExpired(attempt);
        return detail(attempt);
    }

    private Detail detail(MockAttempt attempt) {
        List<ConfirmedAnswer> confirmed = answerRepository.findByMockAttemptId(attempt.getId()).stream()
                .filter(answer -> "saved".equals(answer.getSaveStatus()))
                .map(answer -> new ConfirmedAnswer(answer.getPaperItemId(),
                        JsonHelper.toStringList(answer.getAnswerJson()),
                        answer.getAnswerVersion(), answer.getSaveStatus()))
                .toList();
        return new Detail(MockAttemptSummary.from(attempt), timing(attempt), confirmed);
    }

    private Timing timing(MockAttempt attempt) {
        Instant now = Instant.now();
        long remaining = Math.max(0, Duration.between(now, attempt.getExpiresAt()).getSeconds());
        return new Timing(attempt.getStartedAt(), attempt.getExpiresAt(), remaining, now);
    }

    public Map<String, Object> getPaper(String id) {
        MockAttempt attempt = getAttemptEntity(id);
        SecurityUtils.requireOwner(attempt.getEmployeeId());
        return paper(id);
    }

    private Map<String, Object> paper(String id) {
        List<MockPaperItem> items = paperItemRepository.findByMockAttemptIdOrderByItemOrderAsc(id);
        return PaperHelper.buildPaper(id, sources(items), questionService::requireVersions);
    }

    private List<PaperHelper.PaperItemSource> sources(List<MockPaperItem> items) {
        return items.stream()
                .map(item -> new PaperHelper.PaperItemSource(item.getId(), item.getItemOrder(),
                        item.getQuestionVersionId(), item.getScore()))
                .toList();
    }

    @Transactional
    public SaveAnswerResponse saveAnswer(String attemptId, String itemId, SaveAnswerRequest request) {
        MockAttempt attempt = submissions.lockOwnedAttempt(attemptId);
        ensureInProgress(attempt);
        if (!paperItemRepository.existsByIdAndMockAttemptId(itemId, attemptId)) {
            throw BusinessException.of(ErrorCode.NOT_FOUND, "试题不存在", 404);
        }

        MockAnswer answer = answerRepository.findByMockAttemptIdAndPaperItemId(attemptId, itemId)
                .orElseGet(() -> {
                    MockAnswer a = new MockAnswer();
                    a.setId(IdGenerator.newId("mans"));
                    a.setMockAttemptId(attemptId);
                    a.setPaperItemId(itemId);
                    a.setAnswerVersion(0);
                    return a;
                });

        if (request.answerVersion() == answer.getAnswerVersion()
                && request.answer().equals(JsonHelper.toStringList(answer.getAnswerJson()))) {
            return new SaveAnswerResponse(itemId, answer.getAnswerVersion(), "saved", answer.getConfirmedAt());
        }
        if (request.answerVersion() <= answer.getAnswerVersion()) {
            throw BusinessException.of(ErrorCode.ANS_VERSION_CONFLICT, "答案版本冲突", 409);
        }

        answer.setAnswerJson(JsonHelper.toJson(request.answer()));
        answer.setAnswerVersion(request.answerVersion());
        answer.setSaveStatus("saved");
        answer.setConfirmedAt(Instant.now());
        answerRepository.save(answer);

        return new SaveAnswerResponse(itemId, answer.getAnswerVersion(), "saved", answer.getConfirmedAt());
    }

    private void ensureInProgress(MockAttempt attempt) {
        if (!MockAttempt.IN_PROGRESS.equals(attempt.getStatus())) {
            throw BusinessException.of(ErrorCode.ANS_ATTEMPT_TERMINATED, "模拟已结束", 409);
        }
        if (!Instant.now().isBefore(attempt.getExpiresAt())) {
            throw BusinessException.of(ErrorCode.ANS_ATTEMPT_TERMINATED, "模拟已超时", 409);
        }
    }

    private MockAttempt getAttemptEntity(String id) {
        return attemptRepository.findById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "模拟尝试不存在", 404));
    }
}
