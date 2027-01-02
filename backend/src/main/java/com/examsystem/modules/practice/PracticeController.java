package com.examsystem.modules.practice;

import com.examsystem.common.ApiResponse;
import com.examsystem.common.MetaFactory;
import com.examsystem.common.PageDto;
import com.examsystem.modules.practice.dto.AnswerFeedback;
import com.examsystem.modules.practice.dto.CreatePracticeSessionRequest;
import com.examsystem.modules.practice.dto.PracticeAnswerRequest;
import com.examsystem.modules.practice.dto.PracticeBank;
import com.examsystem.modules.practice.dto.PracticeSessionResponse;
import com.examsystem.modules.practice.dto.WrongBookItem;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/practice")
public class PracticeController {

    private final PracticeService practiceService;
    private final PracticeQuestionSelector selector;
    private final PracticeReviewService reviews;
    private final MetaFactory metaFactory;

    public PracticeController(PracticeService practiceService, PracticeQuestionSelector selector,
                              PracticeReviewService reviews, MetaFactory metaFactory) {
        this.practiceService = practiceService;
        this.selector = selector;
        this.reviews = reviews;
        this.metaFactory = metaFactory;
    }

    @GetMapping("/banks")
    public ApiResponse<List<PracticeBank>> listBanks() {
        return ApiResponse.ok(selector.listBanks(), metaFactory.build());
    }

    @GetMapping("/banks/{bankId}/taxonomy")
    public ApiResponse<List<Map<String, Object>>> taxonomy(@PathVariable String bankId,
            @RequestParam(defaultValue = "false") boolean wrongBook) {
        return ApiResponse.ok(selector.listTaxonomy(bankId, wrongBook), metaFactory.build());
    }

    @GetMapping("/sessions/active")
    public ApiResponse<Object> getActiveSession() {
        var active = reviews.getActiveSession();
        return ApiResponse.ok(active.isPresent() ? active.get() : Map.of(), metaFactory.build());
    }

    @PostMapping("/sessions")
    public ResponseEntity<ApiResponse<PracticeSessionResponse>> createSession(
            @Valid @RequestBody CreatePracticeSessionRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(practiceService.createSession(request), metaFactory.build()));
    }

    @GetMapping("/sessions/{id}")
    public ApiResponse<PracticeSessionResponse> getSession(@PathVariable String id) {
        return ApiResponse.ok(reviews.getSession(id), metaFactory.build());
    }

    @GetMapping("/sessions/{id}/review")
    public ApiResponse<PracticeSessionResponse> getReview(@PathVariable String id) {
        return ApiResponse.ok(reviews.getReview(id), metaFactory.build());
    }

    @PostMapping("/sessions/{id}/answers")
    public ApiResponse<AnswerFeedback> submitAnswer(
            @PathVariable String id, @Valid @RequestBody PracticeAnswerRequest body
    ) {
        AnswerFeedback feedback = practiceService.submitAnswer(id, body.questionVersionId(), body.answer());
        return ApiResponse.ok(feedback, metaFactory.build());
    }

    @PostMapping("/sessions/{id}/finish")
    public ApiResponse<Object> finishSession(@PathVariable String id) {
        practiceService.finishSession(id);
        return ApiResponse.ok(Map.of(), metaFactory.build());
    }

    @PostMapping("/sessions/{id}/abandon")
    public ApiResponse<Object> abandonSession(@PathVariable String id) {
        practiceService.abandonSession(id);
        return ApiResponse.ok(Map.of(), metaFactory.build());
    }

    @GetMapping("/wrong-book")
    public ApiResponse<PageDto<WrongBookItem>> listWrongBook(
            @RequestParam(required = false) String questionBankId,
            @RequestParam(required = false) String categoryId,
            @RequestParam(required = false) String knowledgePointId,
            @RequestParam(defaultValue = "false") boolean history,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize
    ) {
        return ApiResponse.ok(reviews.listWrongBook(questionBankId, categoryId, knowledgePointId,
                history, page, pageSize), metaFactory.build());
    }

    @GetMapping("/records")
    public ApiResponse<PageDto<PracticeSessionResponse>> listRecords(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize
    ) {
        return ApiResponse.ok(reviews.listRecords(page, pageSize), metaFactory.build());
    }
}
