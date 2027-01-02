package com.examsystem.modules.question;

import com.examsystem.common.ApiResponse;
import com.examsystem.common.MetaFactory;
import com.examsystem.common.PageDto;
import com.examsystem.modules.question.dto.CategoryDto;
import com.examsystem.modules.question.dto.CopyQuestionRequest;
import com.examsystem.modules.question.dto.CreateQuestionBankRequest;
import com.examsystem.modules.question.dto.CreateQuestionRequest;
import com.examsystem.modules.question.dto.KnowledgePointDto;
import com.examsystem.modules.question.dto.QuestionBankDto;
import com.examsystem.modules.question.dto.QuestionDto;
import com.examsystem.modules.question.dto.QuestionVersionDto;
import com.examsystem.modules.question.dto.QuestionVersionInput;
import com.examsystem.modules.question.dto.TaxonomyNameRequest;
import com.examsystem.modules.question.dto.UpdateQuestionBankRequest;
import com.examsystem.modules.question.dto.UpdateQuestionRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Collections;
import java.util.List;

@RestController
@PreAuthorize("hasRole('ADMIN')")
public class QuestionController {

    private final QuestionService questionService;
    private final QuestionVersionService versions;
    private final QuestionBankService banks;
    private final MetaFactory metaFactory;

    public QuestionController(
            QuestionService questionService,
            QuestionVersionService versions,
            QuestionBankService banks,
            MetaFactory metaFactory
    ) {
        this.questionService = questionService;
        this.versions = versions;
        this.banks = banks;
        this.metaFactory = metaFactory;
    }

    @GetMapping("/question-banks")
    public ApiResponse<List<QuestionBankDto>> listBanks() {
        return ApiResponse.ok(banks.listBanks(), metaFactory.build());
    }

    @PostMapping("/question-banks")
    public ResponseEntity<ApiResponse<QuestionBankDto>> createBank(
            @Valid @RequestBody CreateQuestionBankRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(banks.createBank(request), metaFactory.build()));
    }

    @PatchMapping("/question-banks/{id}")
    public ApiResponse<QuestionBankDto> updateBank(
            @PathVariable String id,
            @RequestBody UpdateQuestionBankRequest request
    ) {
        return ApiResponse.ok(banks.updateBank(id, request), metaFactory.build());
    }

    @GetMapping("/question-banks/{bankId}/categories")
    public ApiResponse<List<CategoryDto>> listCategories(@PathVariable String bankId) {
        return ApiResponse.ok(banks.listCategories(bankId), metaFactory.build());
    }

    @PostMapping("/question-banks/{bankId}/categories")
    public ResponseEntity<ApiResponse<CategoryDto>> createCategory(
            @PathVariable String bankId,
            @RequestBody TaxonomyNameRequest body
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(banks.createCategory(bankId, body.name()), metaFactory.build()));
    }

    @PatchMapping("/categories/{id}")
    public ApiResponse<Object> updateCategory(@PathVariable String id, @RequestBody TaxonomyNameRequest body) {
        banks.updateCategory(id, body.name());
        return ApiResponse.ok(Collections.emptyMap(), metaFactory.build());
    }

    @GetMapping("/categories/{categoryId}/knowledge-points")
    public ApiResponse<List<KnowledgePointDto>> listKnowledgePoints(@PathVariable String categoryId) {
        return ApiResponse.ok(banks.listKnowledgePoints(categoryId), metaFactory.build());
    }

    @PostMapping("/categories/{categoryId}/knowledge-points")
    public ResponseEntity<ApiResponse<KnowledgePointDto>> createKnowledgePoint(
            @PathVariable String categoryId,
            @RequestBody TaxonomyNameRequest body
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(banks.createKnowledgePoint(categoryId, body.name()), metaFactory.build()));
    }

    @PatchMapping("/knowledge-points/{id}")
    public ApiResponse<Object> updateKnowledgePoint(@PathVariable String id, @RequestBody TaxonomyNameRequest body) {
        banks.updateKnowledgePoint(id, body.name());
        return ApiResponse.ok(Collections.emptyMap(), metaFactory.build());
    }

    @GetMapping("/question-banks/{bankId}/questions")
    public ApiResponse<PageDto<QuestionDto>> listQuestions(
            @PathVariable String bankId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String categoryId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize
    ) {
        return ApiResponse.ok(questionService.listQuestions(bankId, keyword, categoryId, page, pageSize), metaFactory.build());
    }

    @PostMapping("/question-banks/{bankId}/questions")
    public ResponseEntity<ApiResponse<QuestionDto>> createQuestion(
            @PathVariable String bankId,
            @Valid @RequestBody CreateQuestionRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(versions.createQuestion(bankId, request), metaFactory.build()));
    }

    @GetMapping("/questions/{id}")
    public ApiResponse<QuestionDto> getQuestion(@PathVariable String id) {
        return ApiResponse.ok(questionService.getQuestion(id), metaFactory.build());
    }

    @PatchMapping("/questions/{id}")
    public ApiResponse<Object> updateQuestion(@PathVariable String id, @RequestBody UpdateQuestionRequest request) {
        versions.updateQuestion(id, request);
        return ApiResponse.ok(Collections.emptyMap(), metaFactory.build());
    }

    @PostMapping("/questions/{id}/copy")
    public ResponseEntity<ApiResponse<QuestionDto>> copyQuestion(
            @PathVariable String id,
            @Valid @RequestBody CopyQuestionRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(versions.copyQuestion(id, request), metaFactory.build()));
    }

    @GetMapping("/questions/{id}/versions")
    public ApiResponse<List<QuestionVersionDto>> listVersions(@PathVariable String id) {
        return ApiResponse.ok(questionService.listVersions(id), metaFactory.build());
    }

    @PostMapping("/questions/{id}/versions")
    public ResponseEntity<ApiResponse<QuestionVersionDto>> createVersion(
            @PathVariable String id,
            @Valid @RequestBody QuestionVersionInput input
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(versions.createVersion(id, input), metaFactory.build()));
    }

    @GetMapping("/question-versions/{versionId}")
    public ApiResponse<QuestionVersionDto> getVersion(@PathVariable String versionId) {
        return ApiResponse.ok(questionService.getVersion(versionId), metaFactory.build());
    }
}
