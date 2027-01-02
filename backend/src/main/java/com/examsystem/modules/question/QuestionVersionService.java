package com.examsystem.modules.question;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.JsonHelper;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.question.dto.CopyQuestionRequest;
import com.examsystem.modules.question.dto.CreateQuestionRequest;
import com.examsystem.modules.question.dto.QuestionDto;
import com.examsystem.modules.question.dto.QuestionVersionDto;
import com.examsystem.modules.question.dto.QuestionVersionInput;
import com.examsystem.modules.question.dto.UpdateQuestionRequest;
import com.examsystem.modules.question.entity.Category;
import com.examsystem.modules.question.entity.KnowledgePoint;
import com.examsystem.modules.question.entity.Question;
import com.examsystem.modules.question.entity.QuestionBank;
import com.examsystem.modules.question.entity.QuestionVersion;
import com.examsystem.modules.question.repository.CategoryRepository;
import com.examsystem.modules.question.repository.KnowledgePointRepository;
import com.examsystem.modules.question.repository.QuestionRepository;
import com.examsystem.modules.question.repository.QuestionVersionRepository;
import com.examsystem.modules.scoring.ScoringService;
import com.examsystem.security.SecurityUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.examsystem.modules.question.QuestionBankService.invalid;
import static com.examsystem.modules.question.QuestionService.blankToNull;

@Service
public class QuestionVersionService {

    private final QuestionService questionService;
    private final QuestionBankService banks;
    private final CategoryRepository categoryRepository;
    private final KnowledgePointRepository knowledgePointRepository;
    private final QuestionRepository questionRepository;
    private final QuestionVersionRepository questionVersionRepository;
    private final AuditService auditService;

    public QuestionVersionService(
            QuestionService questionService,
            QuestionBankService banks,
            CategoryRepository categoryRepository,
            KnowledgePointRepository knowledgePointRepository,
            QuestionRepository questionRepository,
            QuestionVersionRepository questionVersionRepository,
            AuditService auditService
    ) {
        this.questionService = questionService;
        this.banks = banks;
        this.categoryRepository = categoryRepository;
        this.knowledgePointRepository = knowledgePointRepository;
        this.questionRepository = questionRepository;
        this.questionVersionRepository = questionVersionRepository;
        this.auditService = auditService;
    }

    @Transactional
    public QuestionDto createQuestion(String bankId, CreateQuestionRequest request) {
        SecurityUtils.requireAdmin();
        banks.lockBank(bankId);
        Question question = newQuestion(bankId, request);
        questionRepository.save(question);

        QuestionVersion version = createVersionEntity(question, 1, request.version());
        questionVersionRepository.save(version);
        auditVersion(version);
        return QuestionDto.detail(question, version.getId());
    }

    private Question newQuestion(String bankId, CreateQuestionRequest request) {
        Question question = new Question();
        question.setId(IdGenerator.newId("q"));
        question.setQuestionBankId(bankId);
        question.setCategoryId(request.categoryId());
        question.setKnowledgePointId(request.knowledgePointId());
        return question;
    }

    @Transactional
    public int createQuestions(String bankId, List<CreateQuestionRequest> requests) {
        SecurityUtils.requireAdmin();
        banks.getBank(bankId);
        if (requests == null || requests.isEmpty()) {
            return 0;
        }
        List<Question> questions = new ArrayList<>(requests.size());
        List<QuestionVersion> versions = new ArrayList<>(requests.size());
        for (CreateQuestionRequest request : requests) {
            Question question = newQuestion(bankId, request);
            questions.add(question);
            versions.add(createVersionEntity(question, 1, request.version()));
        }
        questionRepository.saveAll(questions);
        questionVersionRepository.saveAll(versions);
        auditService.log("question.version.import", "QuestionBank", bankId, null,
                Map.of("versionIds", versions.stream().map(QuestionVersion::getId).toList()), null);
        return questions.size();
    }

    @Transactional
    public QuestionDto copyQuestion(String sourceId, CopyQuestionRequest request) {
        SecurityUtils.requireAdmin();
        Question source = questionService.requireQuestion(sourceId);
        banks.lockBank(request.targetBankId());
        QuestionBank targetBank = questionService.requireActiveBank(request.targetBankId());
        Category category = categoryRepository.findById(request.categoryId())
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "分类不存在", 404));
        if (!targetBank.getId().equals(category.getQuestionBankId())) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "分类不属于目标题库", 422);
        }
        String knowledgePointId = blankToNull(request.knowledgePointId());
        if (knowledgePointId != null) {
            KnowledgePoint knowledgePoint = knowledgePointRepository.findById(knowledgePointId)
                    .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "知识点不存在", 404));
            if (!category.getId().equals(knowledgePoint.getCategoryId())) {
                throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "知识点不属于所选分类", 422);
            }
        }
        QuestionVersion latest = questionVersionRepository.findTopByQuestionIdOrderByVersionNoDesc(sourceId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "题目没有可复制的版本", 404));

        Question copy = new Question();
        copy.setId(IdGenerator.newId("q"));
        copy.setQuestionBankId(targetBank.getId());
        copy.setCategoryId(category.getId());
        copy.setKnowledgePointId(knowledgePointId);
        copy.setStatus("active");
        questionRepository.save(copy);

        QuestionVersion version = createVersionEntity(copy, 1, versionInput(latest));
        questionVersionRepository.save(version);
        auditVersion(version);
        auditService.log(
                "question.copy",
                "Question",
                copy.getId(),
                Map.of("sourceQuestionId", source.getId()),
                Map.of("id", copy.getId(), "questionBankId", copy.getQuestionBankId()),
                null
        );
        return QuestionDto.detail(copy, version.getId());
    }

    private QuestionVersionInput versionInput(QuestionVersion latest) {
        return new QuestionVersionInput(
                latest.getType(),
                latest.getStem(),
                JsonHelper.toMapList(latest.getOptionsJson()),
                JsonHelper.toStringList(latest.getStandardAnswer()),
                latest.getExplanation(),
                latest.getDifficulty(),
                latest.getDefaultScore()
        );
    }

    @Transactional
    public void updateQuestion(String id, UpdateQuestionRequest request) {
        SecurityUtils.requireAdmin();
        Question question = lockQuestionBankAndRead(id);
        String status = request.status();
        boolean moving = request.categoryId() != null || request.knowledgePointId() != null;
        QuestionVersion previous = moving ? checkVersion(id, request.baseVersionId()) : null;
        if (status != null && !status.equals(question.getStatus())) {
            if (!Set.of("active", "disabled").contains(status)) {
                throw invalid("题目状态只能为启用或停用");
            }
            auditService.log("active".equals(status) ? "question.enable" : "question.disable",
                    "Question", id, Map.of("status", question.getStatus()), Map.of("status", status), null);
            question.setStatus(status);
        }
        if (previous != null && moveQuestion(question, request.categoryId(), request.knowledgePointId())) {
            saveRevision(question, previous, versionInput(previous));
        }
        questionRepository.save(question);
    }

    private boolean moveQuestion(Question question, String categoryId, String knowledgePointId) {
        boolean changedCategory = categoryId != null && !categoryId.equals(question.getCategoryId());
        String nextPoint = knowledgePointId != null ? blankToNull(knowledgePointId)
                : changedCategory ? null : question.getKnowledgePointId();
        if (!changedCategory && Objects.equals(nextPoint, question.getKnowledgePointId())) {
            return false;
        }
        if (changedCategory) {
            question.setCategoryId(categoryId);
        }
        question.setKnowledgePointId(nextPoint);
        return true;
    }

    @Transactional
    public QuestionVersionDto createVersion(String questionId, QuestionVersionInput input) {
        SecurityUtils.requireAdmin();
        Question question = lockQuestionBankAndRead(questionId);
        QuestionVersion previous = checkVersion(questionId, input.baseVersionId());
        moveQuestion(question, input.categoryId(), input.knowledgePointId());
        return QuestionVersionDto.from(saveRevision(question, previous, input));
    }

    private QuestionVersion saveRevision(Question question, QuestionVersion previous, QuestionVersionInput input) {
        QuestionVersion version = createVersionEntity(question, previous.getVersionNo() + 1, input);
        questionVersionRepository.save(version);
        auditVersion(version);
        return version;
    }

    private Question lockQuestionBankAndRead(String id) {
        // Do not cache the mutable question before a concurrent bank writer commits.
        banks.lockBank(questionRepository.bankIdFor(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "题目不存在", 404)));
        return questionService.requireQuestion(id);
    }

    private QuestionVersion checkVersion(String id, String baseVersionId) {
        if (blankToNull(baseVersionId) == null) {
            throw invalid("请提供开始修订时的题目版本");
        }
        QuestionVersion latest = questionVersionRepository.findTopByQuestionIdOrderByVersionNoDesc(id)
                .orElseThrow(() -> invalid("题目缺少可修订的版本"));
        if (!latest.getId().equals(baseVersionId)) {
            throw BusinessException.of(ErrorCode.QST_VERSION_CONFLICT,
                    "题目已更新至 v" + latest.getVersionNo() + "，请对照最新版本后重新修订。", 409);
        }
        return latest;
    }

    private void auditVersion(QuestionVersion v) {
        auditService.log(v.getVersionNo() == 1 ? "question.version.create" : "question.version.revise",
                "Question", v.getQuestionId(), Map.of("versionNo", v.getVersionNo() - 1),
                Map.of("versionId", v.getId(), "versionNo", v.getVersionNo(), "categoryId", v.getCategoryIdSnapshot()), null);
    }

    private QuestionVersion createVersionEntity(Question question, int versionNo, QuestionVersionInput input) {
        validateContent(input);
        Category category = banks.getCategory(question.getCategoryId());
        if (!category.getQuestionBankId().equals(question.getQuestionBankId())) {
            throw invalid("分类不属于目标题库");
        }
        question.setKnowledgePointId(blankToNull(question.getKnowledgePointId()));
        QuestionVersion version = new QuestionVersion();
        version.setId(IdGenerator.newId("qv"));
        version.setQuestionId(question.getId());
        version.setCategoryIdSnapshot(category.getId());
        version.setCategoryNameSnapshot(category.getName());
        if (question.getKnowledgePointId() != null) {
            KnowledgePoint point = knowledgePointRepository.findById(question.getKnowledgePointId())
                    .orElseThrow(() -> invalid("知识点不存在"));
            if (!category.getId().equals(point.getCategoryId())) {
                throw invalid("知识点不属于所选分类");
            }
            version.setKnowledgePointIdSnapshot(point.getId());
            version.setKnowledgePointNameSnapshot(point.getName());
        }
        version.setVersionNo(versionNo);
        version.setType(input.type());
        version.setStem(input.stem());
        version.setOptionsJson(JsonHelper.toJson(input.options() != null ? input.options() : List.of()));
        boolean essay = "essay".equals(input.type());
        version.setEssayAlternatives(essay);
        version.setStandardAnswer(JsonHelper.toJson(essay ? essayAnswers(input) : input.standardAnswer()));
        version.setExplanation(input.explanation());
        version.setDifficulty(input.difficulty() != null ? input.difficulty() : "medium");
        version.setDefaultScore(input.defaultScore() != null ? input.defaultScore() : BigDecimal.ONE);
        return version;
    }

    private static void validateContent(QuestionVersionInput input) {
        if (!QuestionText.isPlain(input.stem()) || !QuestionText.isPlain(input.explanation())
                || input.standardAnswer().stream().anyMatch(a -> a == null || !QuestionText.isPlain(a))
                || input.options() != null && input.options().stream().anyMatch(o -> o == null
                || !(o.get("text") instanceof String text) || !QuestionText.isPlain(text)
                || !Set.of("key", "text").containsAll(o.keySet()))) {
            throw invalid("题干、选项、答案和解析仅允许纯文本与换行");
        }
        if (input.defaultScore() != null && (input.defaultScore().signum() <= 0
                || input.defaultScore().stripTrailingZeros().scale() > 2
                || input.defaultScore().compareTo(BigDecimal.valueOf(100_000_000)) >= 0)) {
            throw invalid("分值须为正数，最多 8 位整数和 2 位小数");
        }
    }

    private static List<String> essayAnswers(QuestionVersionInput input) {
        if (input.options() != null && !input.options().isEmpty()) {
            throw invalid("解答题不能包含选项");
        }
        Map<String, String> distinct = new LinkedHashMap<>();
        for (String answer : input.standardAnswer()) {
            String key = ScoringService.normalizeEssay(answer);
            if (key.isEmpty()) {
                throw invalid("参考答案不能为空");
            }
            distinct.putIfAbsent(key, answer.strip());
        }
        if (distinct.isEmpty()) {
            throw invalid("请填写参考答案");
        }
        return List.copyOf(distinct.values());
    }
}
