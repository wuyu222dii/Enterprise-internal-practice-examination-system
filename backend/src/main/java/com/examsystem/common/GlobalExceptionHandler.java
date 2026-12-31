package com.examsystem.common;

import com.examsystem.modules.audit.AuditService;
import com.examsystem.security.SecurityUtils;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final MetaFactory metaFactory;

    private final AuditService audit;
    private final HttpServletRequest request;

    public GlobalExceptionHandler(MetaFactory metaFactory, AuditService audit, HttpServletRequest request) {
        this.audit = audit;
        this.request = request;
        this.metaFactory = metaFactory;
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResponse> handleBusinessException(BusinessException ex) {
        if (ex.getHttpStatus() == 403 || ex.getHttpStatus() == 409 || ex.getHttpStatus() == 422) {
            recordRejection(ex.getCode().name());
        }
        ApiError error = new ApiError(ex.getCode(), ex.getMessage(), null);
        return ResponseEntity.status(ex.getHttpStatus())
                .body(new ErrorResponse(error, metaFactory.build()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidationException(MethodArgumentNotValidException ex) {
        recordRejection("VALIDATION_ERROR");
        Map<String, Object> details = new LinkedHashMap<>();
        for (FieldError fieldError : ex.getBindingResult().getFieldErrors()) {
            details.put(fieldError.getField(), fieldError.getDefaultMessage());
        }
        ApiError error = new ApiError(
                ErrorCode.VALIDATION_ERROR,
                "请求参数校验失败",
                details
        );
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                .body(new ErrorResponse(error, metaFactory.build()));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ErrorResponse> handleAccessDenied(AccessDeniedException ex) {
        recordRejection("SEC_FORBIDDEN");
        ApiError error = new ApiError(ErrorCode.SEC_FORBIDDEN, "无权访问该资源", null);
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorResponse(error, metaFactory.build()));
    }

    private void recordRejection(String code) {
        var principal = SecurityUtils.getCurrentPrincipal();
        if (principal == null) return;
        Object variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        Object id = variables instanceof Map<?, ?> map ? map.get("id") : null;
        String targetId = id != null && id.toString().matches("[A-Za-z0-9_-]{1,32}") ? id.toString() : null;
        Object route = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        audit.logAs(principal.getEmployeeId(), principal.isAdmin() ? "admin" : "employee",
                "security.reject", "Request", targetId, "failure",
                request.getMethod() + " " + (route == null ? "unmapped" : route) + " " + code);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorResponse> handleSize() {
        return handleBusinessException(BusinessException.of(ErrorCode.IMP_FILE_TOO_LARGE, "文件超过大小限制", 422));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> invalidBody() {
        return handleBusinessException(BusinessException.of(ErrorCode.VALIDATION_ERROR, "请求字段或格式无效", 422));
    }

    @ExceptionHandler({HttpRequestMethodNotSupportedException.class, NoResourceFoundException.class})
    public ResponseEntity<ErrorResponse> unsupported(Exception ex) {
        recordRejection("UNSUPPORTED_OPERATION");
        return handleBusinessException(BusinessException.of(ErrorCode.NOT_FOUND, "不支持此操作",
                ex instanceof NoResourceFoundException ? 404 : 405));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleGenericException(Exception ex) {
        log.error("Unhandled exception {} requestId={}", ex.getClass().getName(), RequestContext.getRequestId());
        ApiError error = new ApiError(ErrorCode.INTERNAL_ERROR, "服务器内部错误", null);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new ErrorResponse(error, metaFactory.build()));
    }
}
