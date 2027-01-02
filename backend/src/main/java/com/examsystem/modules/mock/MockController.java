package com.examsystem.modules.mock;

import com.examsystem.common.ApiResponse;
import com.examsystem.common.MetaFactory;
import com.examsystem.common.PageDto;
import com.examsystem.modules.mock.dto.CreateMockAttemptRequest;
import com.examsystem.modules.mock.dto.MockAttemptSummary;
import com.examsystem.modules.mock.dto.MockAttemptSummary.Created;
import com.examsystem.modules.mock.dto.MockAttemptSummary.Detail;
import com.examsystem.modules.mock.dto.MockBank;
import com.examsystem.modules.mock.dto.SaveAnswerRequest;
import com.examsystem.modules.mock.dto.SaveAnswerResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/mock")
public class MockController {

    private final MockService mockService;
    private final MockSubmissionService submissions;
    private final MockReviewService reviews;
    private final MetaFactory metaFactory;

    public MockController(MockService mockService, MockSubmissionService submissions,
                          MockReviewService reviews, MetaFactory metaFactory) {
        this.mockService = mockService;
        this.submissions = submissions;
        this.reviews = reviews;
        this.metaFactory = metaFactory;
    }

    @GetMapping("/banks")
    public ApiResponse<List<MockBank>> listBanks() {
        return ApiResponse.ok(mockService.listBanks(), metaFactory.build());
    }

    @GetMapping("/attempts/active")
    public ApiResponse<Object> getActiveAttempt() {
        var active = mockService.getActiveAttempt();
        return ApiResponse.ok(active.isPresent() ? active.get() : Map.of(), metaFactory.build());
    }

    @PostMapping("/attempts")
    public ResponseEntity<ApiResponse<Created>> createAttempt(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreateMockAttemptRequest request
    ) {
        Created result = mockService.createAttempt(request, idempotencyKey);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(result, metaFactory.build()));
    }

    @GetMapping("/attempts/{id}")
    public ApiResponse<Detail> getAttempt(@PathVariable String id) {
        return ApiResponse.ok(mockService.getAttempt(id), metaFactory.build());
    }

    @GetMapping("/attempts/{id}/paper")
    public ApiResponse<Map<String, Object>> getPaper(@PathVariable String id) {
        return ApiResponse.ok(mockService.getPaper(id), metaFactory.build());
    }

    @PutMapping("/attempts/{id}/answers/{itemId}")
    public ApiResponse<SaveAnswerResponse> saveAnswer(
            @PathVariable String id,
            @PathVariable String itemId,
            @Valid @RequestBody SaveAnswerRequest request
    ) {
        return ApiResponse.ok(mockService.saveAnswer(id, itemId, request), metaFactory.build());
    }

    @PostMapping("/attempts/{id}/submit")
    public ApiResponse<MockAttemptSummary> submit(
            @PathVariable String id,
            @RequestHeader("Idempotency-Key") String idempotencyKey
    ) {
        return ApiResponse.ok(submissions.submit(id), metaFactory.build());
    }

    @PostMapping("/attempts/{id}/abandon")
    public ApiResponse<MockAttemptSummary> abandon(@PathVariable String id) {
        return ApiResponse.ok(submissions.abandon(id), metaFactory.build());
    }

    @GetMapping("/attempts/{id}/result")
    public ApiResponse<Map<String, Object>> getResult(@PathVariable String id) {
        return ApiResponse.ok(reviews.getResult(id), metaFactory.build());
    }

    @GetMapping("/records")
    public ApiResponse<PageDto<MockAttemptSummary>> listRecords(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize
    ) {
        return ApiResponse.ok(reviews.listRecords(page, pageSize), metaFactory.build());
    }
}
