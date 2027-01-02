package com.examsystem.modules.auth;

import com.examsystem.common.ApiResponse;
import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.MetaFactory;
import com.examsystem.modules.auth.dto.BindMiniProgramRequest;
import com.examsystem.modules.auth.dto.ChangePasswordRequest;
import com.examsystem.modules.auth.dto.LoginRequest;
import com.examsystem.modules.auth.dto.LoginResponse;
import com.examsystem.modules.auth.dto.OpenIdResponse;
import com.examsystem.modules.auth.dto.PasswordResetRequest;
import com.examsystem.modules.auth.dto.ResolveOpenIdRequest;
import com.examsystem.modules.auth.dto.SessionResponse;
import com.examsystem.modules.auth.dto.SmsSendRequest;
import com.examsystem.modules.auth.dto.SmsVerifyRequest;
import com.examsystem.modules.auth.dto.SmsVerifyResponse;
import com.examsystem.modules.auth.dto.UnbindMiniProgramRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.DeferredResult;

import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/auth")
public class AuthController {

    private static final int LOGIN_CONCURRENCY = 8;

    private final AuthService authService;
    private final WechatBindingService wechatBindingService;
    private final SmsChallengeService smsChallengeService;
    private final MetaFactory metaFactory;
    private final Optional<LoginThrottle> loginThrottle;
    // Queue before the transaction so password checks and audit waits cannot exhaust the 60 connections.
    private final Semaphore loginSlots = new Semaphore(LOGIN_CONCURRENCY, true);
    private final Semaphore miniLoginSlots = new Semaphore(LOGIN_CONCURRENCY, true);

    public AuthController(
            AuthService authService,
            WechatBindingService wechatBindingService,
            SmsChallengeService smsChallengeService,
            MetaFactory metaFactory,
            Optional<LoginThrottle> loginThrottle
    ) {
        this.wechatBindingService = wechatBindingService;
        this.smsChallengeService = smsChallengeService;
        this.loginThrottle = loginThrottle;
        this.authService = authService;
        this.metaFactory = metaFactory;
    }

    @PostMapping("/login")
    public Object login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) throws InterruptedException {
        boolean mini = "miniProgram".equals(request.clientType());
        if (!mini && "public".equals(http.getHeader("X-Exam-Entry"))) {
            throw BusinessException.of(ErrorCode.SEC_FORBIDDEN, "请在企业内网登录", 403);
        }
        // A slow WeChat exchange must not take an exam login slot.
        Semaphore slots = mini ? miniLoginSlots : loginSlots;
        slots.acquire();
        try {
            return authenticate(request, http);
        } finally {
            slots.release();
        }
    }

    private Object authenticate(LoginRequest request, HttpServletRequest http) {
        LoginResponse response;
        try {
            response = authService.login(request);
        } catch (BusinessException ex) {
            authService.auditLoginFailure(request.employeeNo(), ex.getCode());
            if (ex.getCode() != ErrorCode.AUTH_INVALID_CREDENTIALS) {
                throw ex;
            }
            long delay = loginThrottle.map(throttle -> throttle.recordFailure(http.getRemoteAddr())).orElse(0L);
            if (delay == 0) {
                throw ex;
            }
            // Release the servlet thread while delaying only this failed response.
            var result = new DeferredResult<ApiResponse<LoginResponse>>();
            CompletableFuture.delayedExecutor(delay, TimeUnit.MILLISECONDS).execute(() -> result.setErrorResult(ex));
            return result;
        }
        authService.auditLoginSuccess(response.session());
        return ApiResponse.ok(response, metaFactory.build());
    }

    @GetMapping("/session")
    public ApiResponse<SessionResponse> getSession() {
        SessionResponse response = new SessionResponse(authService.getCurrentSession());
        return ApiResponse.ok(response, metaFactory.build());
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout() {
        authService.logout();
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/change-password")
    public ApiResponse<Object> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        authService.changePassword(request);
        return ApiResponse.ok(Collections.emptyMap(), metaFactory.build());
    }

    @PostMapping("/sms/send")
    public ApiResponse<Object> sendSms(@Valid @RequestBody SmsSendRequest request) {
        smsChallengeService.sendSms(request);
        return ApiResponse.ok(Collections.emptyMap(), metaFactory.build());
    }

    @PostMapping("/sms/verify")
    public ApiResponse<SmsVerifyResponse> verifySms(@Valid @RequestBody SmsVerifyRequest request) {
        return ApiResponse.ok(smsChallengeService.verifySms(request), metaFactory.build());
    }

    @PostMapping("/password-reset")
    public ApiResponse<Object> passwordReset(@Valid @RequestBody PasswordResetRequest request) {
        try {
            authService.auditReset(authService.passwordReset(request));
        } catch (BusinessException ex) {
            authService.auditReset(null);
            throw ex;
        }
        return ApiResponse.ok(Collections.emptyMap(), metaFactory.build());
    }

    @PostMapping("/mini-program/bind")
    public ApiResponse<Object> bindMiniProgram(@Valid @RequestBody BindMiniProgramRequest request) {
        wechatBindingService.bindMiniProgram(request);
        return ApiResponse.ok(Collections.emptyMap(), metaFactory.build());
    }

    @PostMapping("/mini-program/unbind")
    public ApiResponse<Object> unbindMiniProgram(@Valid @RequestBody UnbindMiniProgramRequest request) {
        wechatBindingService.unbindMiniProgram(request);
        return ApiResponse.ok(Collections.emptyMap(), metaFactory.build());
    }

    @PostMapping("/mini-program/openid")
    public ApiResponse<OpenIdResponse> resolveOpenId(@Valid @RequestBody ResolveOpenIdRequest request) {
        return ApiResponse.ok(wechatBindingService.resolveOpenId(request), metaFactory.build());
    }
}
