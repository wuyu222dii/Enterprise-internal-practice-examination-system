package com.examsystem.modules.question;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.modules.question.dto.CategoryDto;
import com.examsystem.modules.question.dto.CreateQuestionBankRequest;
import com.examsystem.modules.question.dto.KnowledgePointDto;
import com.examsystem.modules.question.dto.QuestionBankDto;
import com.examsystem.modules.question.dto.UpdateQuestionBankRequest;
import com.examsystem.modules.question.entity.Category;
import com.examsystem.modules.question.entity.KnowledgePoint;
import com.examsystem.modules.question.entity.QuestionBank;
import com.examsystem.modules.question.repository.CategoryRepository;
import com.examsystem.modules.question.repository.KnowledgePointRepository;
import com.examsystem.modules.question.repository.QuestionBankRepository;
import com.examsystem.modules.question.repository.QuestionRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class QuestionBankService {

    private final QuestionBankRepository questionBankRepository;
    private final CategoryRepository categoryRepository;
    private final KnowledgePointRepository knowledgePointRepository;
    private final QuestionRepository questionRepository;

    public QuestionBankService(
            QuestionBankRepository questionBankRepository,
            CategoryRepository categoryRepository,
            KnowledgePointRepository knowledgePointRepository,
            QuestionRepository questionRepository
    ) {
        this.questionBankRepository = questionBankRepository;
        this.categoryRepository = categoryRepository;
        this.knowledgePointRepository = knowledgePointRepository;
        this.questionRepository = questionRepository;
    }

    public List<QuestionBankDto> listBanks() {
        SecurityUtils.requireAdmin();
        Map<String, Long> counts = questionRepository.countByBank("active").stream()
                .collect(Collectors.toMap(QuestionRepository.BankCount::getBankId, QuestionRepository.BankCount::getTotal));
        return questionBankRepository.findAll().stream()
                .map(bank -> QuestionBankDto.from(bank, counts.getOrDefault(bank.getId(), 0L))).toList();
    }

    @Transactional
    public QuestionBankDto createBank(CreateQuestionBankRequest request) {
        SecurityUtils.requireAdmin();
        QuestionBank bank = new QuestionBank();
        bank.setId(IdGenerator.newId("qb"));
        bank.setName(request.name());
        bank.setPracticeEnabled(Boolean.TRUE.equals(request.practiceEnabled()));
        bank.setMockEnabled(Boolean.TRUE.equals(request.mockEnabled()));
        questionBankRepository.save(bank);
        return bankToDto(bank);
    }

    @Transactional
    public QuestionBankDto updateBank(String id, UpdateQuestionBankRequest request) {
        SecurityUtils.requireAdmin();
        QuestionBank bank = lockBank(id);
        if (request.name() != null) {
            bank.setName(request.name());
        }
        if (request.status() != null) {
            bank.setStatus(request.status());
        }
        if (request.practiceEnabled() != null) {
            bank.setPracticeEnabled(request.practiceEnabled());
        }
        if (request.mockEnabled() != null) {
            bank.setMockEnabled(request.mockEnabled());
        }
        questionBankRepository.save(bank);
        return bankToDto(bank);
    }

    public List<CategoryDto> listCategories(String bankId) {
        SecurityUtils.requireAdmin();
        getBank(bankId);
        return categoryRepository.findByQuestionBankIdOrderByNameAsc(bankId).stream()
                .map(CategoryDto::from).toList();
    }

    @Transactional
    public CategoryDto createCategory(String bankId, String name) {
        SecurityUtils.requireAdmin();
        lockBank(bankId);
        name = validName(name);
        categoryRepository.findByQuestionBankIdAndName(bankId, name).ifPresent(c -> {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "分类名称重复", 422);
        });
        return CategoryDto.from(saveCategory(bankId, name));
    }

    private Category saveCategory(String bankId, String name) {
        Category category = new Category();
        category.setId(IdGenerator.newId("cat"));
        category.setQuestionBankId(bankId);
        category.setName(name);
        return categoryRepository.save(category);
    }

    @Transactional
    public void updateCategory(String id, String name) {
        SecurityUtils.requireAdmin();
        Category category = categoryRepository.findById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "分类不存在", 404));
        lockBank(category.getQuestionBankId());
        String next = validName(name);
        if (categoryRepository.findByQuestionBankIdAndName(category.getQuestionBankId(), next)
                .filter(other -> !other.getId().equals(id)).isPresent()) {
            throw invalid("该题库已有同名分类");
        }
        category.setName(next);
        categoryRepository.save(category);
    }

    public List<KnowledgePointDto> listKnowledgePoints(String categoryId) {
        SecurityUtils.requireAdmin();
        return knowledgePointRepository.findByCategoryIdOrderByNameAsc(categoryId).stream()
                .map(KnowledgePointDto::from).toList();
    }

    @Transactional
    public KnowledgePointDto createKnowledgePoint(String categoryId, String name) {
        SecurityUtils.requireAdmin();
        Category category = getCategory(categoryId);
        lockBank(category.getQuestionBankId());
        name = validName(name);
        if (knowledgePointRepository.findByCategoryIdAndName(categoryId, name).isPresent()) {
            throw invalid("该分类已有同名知识点");
        }
        return KnowledgePointDto.from(saveKnowledgePoint(categoryId, name));
    }

    private KnowledgePoint saveKnowledgePoint(String categoryId, String name) {
        KnowledgePoint point = new KnowledgePoint();
        point.setId(IdGenerator.newId("kp"));
        point.setCategoryId(categoryId);
        point.setName(name);
        return knowledgePointRepository.save(point);
    }

    @Transactional
    public void updateKnowledgePoint(String id, String name) {
        SecurityUtils.requireAdmin();
        KnowledgePoint kp = knowledgePointRepository.findById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "知识点不存在", 404));
        lockBank(getCategory(kp.getCategoryId()).getQuestionBankId());
        String next = validName(name);
        if (knowledgePointRepository.findByCategoryIdAndName(kp.getCategoryId(), next)
                .filter(other -> !other.getId().equals(id)).isPresent()) {
            throw invalid("该分类已有同名知识点");
        }
        kp.setName(next);
        knowledgePointRepository.save(kp);
    }

    public boolean categoryExists(String bankId, String name) {
        return categoryRepository.findByQuestionBankIdAndName(bankId, name).isPresent();
    }

    public boolean knowledgePointExists(String bankId, String categoryName, String knowledgePointName) {
        return categoryRepository.findByQuestionBankIdAndName(bankId, categoryName)
                .flatMap(category -> knowledgePointRepository.findByCategoryIdAndName(category.getId(), knowledgePointName))
                .isPresent();
    }

    @Transactional
    public String getOrCreateCategory(String bankId, String name) {
        SecurityUtils.requireAdmin();
        getBank(bankId);
        return categoryRepository.findByQuestionBankIdAndName(bankId, name)
                .map(Category::getId)
                .orElseGet(() -> saveCategory(bankId, name).getId());
    }

    @Transactional
    public String getOrCreateKnowledgePoint(String categoryId, String name) {
        SecurityUtils.requireAdmin();
        return knowledgePointRepository.findByCategoryIdAndName(categoryId, name)
                .map(KnowledgePoint::getId)
                .orElseGet(() -> saveKnowledgePoint(categoryId, name).getId());
    }

    // Called from a write transaction before checking version or import snapshots.
    public QuestionBank lockBank(String id) {
        return questionBankRepository.findLockedById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "题库不存在", 404));
    }

    private static String validName(String name) {
        if (name == null || name.isBlank() || name.strip().length() > 200) {
            throw invalid("名称须为 1 至 200 个字符");
        }
        return name.strip();
    }

    Category getCategory(String id) {
        return categoryRepository.findById(id).orElseThrow(() -> invalid("分类不存在"));
    }

    QuestionBank getBank(String id) {
        return questionBankRepository.findById(id)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "题库不存在", 404));
    }

    private QuestionBankDto bankToDto(QuestionBank bank) {
        return QuestionBankDto.from(bank, questionRepository.countByQuestionBankIdAndStatus(bank.getId(), "active"));
    }

    static BusinessException invalid(String message) {
        return BusinessException.of(ErrorCode.VALIDATION_ERROR, message, 422);
    }
}
