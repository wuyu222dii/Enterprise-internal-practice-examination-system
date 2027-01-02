package com.examsystem.modules.exam;

import com.examsystem.common.ApiResponse;
import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.MetaFactory;
import com.examsystem.modules.exam.dto.SaveAnswerRequest;
import com.examsystem.modules.exam.dto.SaveAnswerResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.Semaphore;

@RestController
public class AttemptController {

    private static final int MAX_CONCURRENT_OPENINGS = 8;

    private final ExamAttemptService attempts;
    private final ExamPaperService papers;
    private final ExamResultService results;
    private final ExamOpeningService opening;
    private final MetaFactory metaFactory;
    // Bound concurrent paper creation before borrowing connections needed by answer saves.
    private final Semaphore openingSlots = new Semaphore(MAX_CONCURRENT_OPENINGS, true);

    public AttemptController(ExamAttemptService attempts, ExamPaperService papers, ExamResultService results,
                             ExamOpeningService opening, MetaFactory metaFactory) {
        this.attempts = attempts;
        this.papers = papers;
        this.results = results;
        this.opening = opening;
        this.metaFactory = metaFactory;
    }

    @PostMapping("/exams/{id}/attempts")
    public ResponseEntity<ApiResponse<Map<String, Object>>> startAttempt(
            @PathVariable String id,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody(required = false) Map<String, Object> body
    ) throws InterruptedException {
        if (body != null && !body.isEmpty()) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "开卷不接受自定义参数", 422);
        }
        openingSlots.acquire();
        try {
            return ResponseEntity.ok(ApiResponse.ok(opening.startAttempt(id, idempotencyKey), metaFactory.build()));
        } finally {
            openingSlots.release();
        }
    }

    @GetMapping("/attempts/{id}")
    public ApiResponse<Map<String, Object>> getAttempt(@PathVariable String id) {
        return ApiResponse.ok(papers.getAttemptDetail(id), metaFactory.build());
    }

    @GetMapping("/attempts/{id}/paper")
    public ApiResponse<Map<String, Object>> getPaper(@PathVariable String id) {
        return ApiResponse.ok(papers.getPaper(id), metaFactory.build());
    }

    @PutMapping("/attempts/{id}/answers/{itemId}")
    public ApiResponse<SaveAnswerResponse> saveAnswer(
            @PathVariable String id,
            @PathVariable String itemId,
            @Valid @RequestBody SaveAnswerRequest request
    ) {
        return ApiResponse.ok(attempts.saveAnswer(id, itemId, request), metaFactory.build());
    }

    @PostMapping("/attempts/{id}/submit")
    public ApiResponse<Object> submit(
            @PathVariable String id,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody(required = false) Map<String, String> body
    ) {
        if (body != null && body.keySet().stream().anyMatch(key -> !"reason".equals(key))) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "交卷仅允许指定提交原因", 422);
        }
        String reason = body != null ? body.getOrDefault("reason", "manual") : "manual";
        attempts.submitOnce(id, idempotencyKey, reason);
        return ApiResponse.ok(Collections.emptyMap(), metaFactory.build());
    }

    @GetMapping("/attempts/{id}/result")
    public ApiResponse<Map<String, Object>> getResult(@PathVariable String id) {
        return ApiResponse.ok(results.getAttemptResult(id), metaFactory.build());
    }
}
