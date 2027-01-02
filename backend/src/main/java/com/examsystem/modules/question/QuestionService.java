package com.examsystem.modules.question;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.PageDto;
import com.examsystem.modules.question.dto.QuestionDto;
import com.examsystem.modules.question.dto.QuestionVersionDto;
import com.examsystem.modules.question.entity.Category;
import com.examsystem.modules.question.entity.KnowledgePoint;
import com.examsystem.modules.question.entity.Question;
import com.examsystem.modules.question.entity.QuestionBank;
import com.examsystem.modules.question.entity.QuestionVersion;
import com.examsystem.modules.question.repository.CategoryRepository;
import com.examsystem.modules.question.repository.KnowledgePointRepository;
import com.examsystem.modules.question.repository.QuestionRepository;
import com.examsystem.modules.question.repository.QuestionVersionRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static com.examsystem.modules.question.QuestionBankService.invalid;

@Service
public class QuestionService {

    private final QuestionBankService banks;
    private final CategoryRepository categoryRepository;
    private final KnowledgePointRepository knowledgePointRepository;
    private final QuestionRepository questionRepository;
    private final QuestionVersionRepository questionVersionRepository;

    public QuestionService(
            QuestionBankService banks,
            CategoryRepository categoryRepository,
            KnowledgePointRepository knowledgePointRepository,
            QuestionRepository questionRepository,
            QuestionVersionRepository questionVersionRepository
    ) {
        this.banks = banks;
        this.categoryRepository = categoryRepository;
        this.knowledgePointRepository = knowledgePointRepository;
        this.questionRepository = questionRepository;
        this.questionVersionRepository = questionVersionRepository;
    }

    public List<Map<String, Object>> listPracticeTaxonomy(String bankId) {
        QuestionBank bank = requireActiveBank(bankId);
        if (!bank.isPracticeEnabled()) {
            throw BusinessException.of(ErrorCode.QST_BANK_DISABLED, "题库未开放练习", 422);
        }
        List<Category> categories = categoryRepository.findByQuestionBankIdOrderByNameAsc(bankId);
        if (categories.isEmpty()) {
            return List.of();
        }
        List<String> ids = categories.stream().map(Category::getId).toList();
        Map<String, List<KnowledgePoint>> points = knowledgePointRepository.findByCategoryIdInOrderByNameAsc(ids)
                .stream().collect(Collectors.groupingBy(KnowledgePoint::getCategoryId));
        // Practice adds per-employee counts to these maps.
        return categories.stream().map(category -> {
            Map<String, Object> dto = practiceCategory(category);
            dto.put("knowledgePoints", points.getOrDefault(category.getId(), List.of()).stream()
                    .map(QuestionService::practicePoint).toList());
            return dto;
        }).toList();
    }

    public PageDto<QuestionDto> listQuestions(String bankId, String keyword, String categoryId, int page, int pageSize) {
        SecurityUtils.requireAdmin();
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw invalid("页码或每页数量不正确");
        }
        Page<Question> result = questionRepository.search(bankId, Objects.toString(keyword, "").strip(),
                Objects.toString(categoryId, "").strip(), PageRequest.of(page - 1, pageSize));
        Map<String, QuestionVersion> latest = new HashMap<>();
        if (result.hasContent()) {
            var ids = result.getContent().stream().map(Question::getId).toList();
            questionVersionRepository.findLatestByQuestionIds(ids).forEach(v -> latest.put(v.getQuestionId(), v));
        }
        List<QuestionDto> items = result.getContent().stream()
                .map(question -> QuestionDto.summary(question, latest.get(question.getId()))).toList();
        return new PageDto<>(items, result.getTotalElements(), page, pageSize);
    }

    public QuestionDto getQuestion(String id) {
        SecurityUtils.requireAdmin();
        Question question = requireQuestion(id);
        String versionId = questionVersionRepository.findTopByQuestionIdOrderByVersionNoDesc(id)
                .map(QuestionVersion::getId).orElse(null);
        return QuestionDto.detail(question, versionId);
    }

    public List<QuestionVersionDto> listVersions(String questionId) {
        SecurityUtils.requireAdmin();
        return questionVersionRepository.findByQuestionIdOrderByVersionNoDesc(questionId).stream()
                .map(QuestionVersionDto::from).toList();
    }

    public QuestionVersionDto getVersion(String versionId) {
        SecurityUtils.requireAdmin();
        QuestionVersion version = questionVersionRepository.findById(versionId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "版本不存在", 404));
        return QuestionVersionDto.from(version);
    }

    public QuestionVersion requireVersion(String versionId) {
        return questionVersionRepository.findById(versionId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "题目版本不存在", 404));
    }

    /**
     * Batch counterpart of {@link #requireVersion}. Paper rendering and scoring touch every item of a
     * 100-question paper, so they must not issue one query per item.
     */
    public Map<String, QuestionVersion> requireVersions(Collection<String> versionIds) {
        if (versionIds.isEmpty()) {
            return Map.of();
        }
        Map<String, QuestionVersion> versions = new HashMap<>();
        for (QuestionVersion version : questionVersionRepository.findAllById(versionIds)) {
            versions.put(version.getId(), version);
        }
        for (String versionId : versionIds) {
            if (!versions.containsKey(versionId)) {
                throw BusinessException.of(ErrorCode.NOT_FOUND, "题目版本不存在: " + versionId, 404);
            }
        }
        return versions;
    }

    public Question requireQuestion(String id) {
        return questionRepository.findById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "题目不存在", 404));
    }

    public QuestionBank requireActiveBank(String bankId) {
        QuestionBank bank = banks.getBank(bankId);
        if (!"active".equals(bank.getStatus())) {
            throw BusinessException.of(ErrorCode.QST_BANK_DISABLED, "题库已停用", 422);
        }
        return bank;
    }

    /**
     * Ids of the drawable candidate versions in a bank, optionally restricted to one question type.
     */
    public List<String> findActiveVersionIdsByBank(String bankId, String type) {
        return findCandidateVersionIds(bankId, type, null, null, null);
    }

    public List<String> findCandidateVersionIds(String bankId, String type, String categoryId,
                                                String knowledgePointId, String difficulty) {
        return questionVersionRepository.findLatestActiveIds(bankId, blankToNull(type), blankToNull(categoryId),
                blankToNull(knowledgePointId), blankToNull(difficulty));
    }

    /**
     * Batch lookup of the owning questions for a set of versions, keyed by question id.
     */
    public Map<String, Question> findQuestionsByIds(Collection<String> questionIds) {
        if (questionIds.isEmpty()) {
            return Map.of();
        }
        Map<String, Question> questions = new HashMap<>();
        for (Question question : questionRepository.findAllById(questionIds)) {
            questions.put(question.getId(), question);
        }
        return questions;
    }

    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    public List<QuestionVersion> latestForImport(String bankId) {
        return questionVersionRepository.findLatestForImport(bankId);
    }

    private static Map<String, Object> practiceCategory(Category c) {
        Map<String, Object> dto = new HashMap<>();
        dto.put("id", c.getId());
        dto.put("questionBankId", c.getQuestionBankId());
        dto.put("name", c.getName());
        return dto;
    }

    private static Map<String, Object> practicePoint(KnowledgePoint kp) {
        Map<String, Object> dto = new HashMap<>();
        dto.put("id", kp.getId());
        dto.put("categoryId", kp.getCategoryId());
        dto.put("name", kp.getName());
        return dto;
    }
}
