package com.examsystem.modules.auth;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.PasswordPolicy;
import com.examsystem.common.protection.FieldCipher;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.auth.dto.BindMiniProgramRequest;
import com.examsystem.modules.auth.dto.ChangePasswordRequest;
import com.examsystem.modules.auth.dto.LoginRequest;
import com.examsystem.modules.auth.dto.LoginResponse;
import com.examsystem.modules.auth.dto.PasswordResetRequest;
import com.examsystem.modules.auth.dto.ResolveOpenIdRequest;
import com.examsystem.modules.auth.dto.SessionDto;
import com.examsystem.modules.auth.dto.SmsSendRequest;
import com.examsystem.modules.auth.dto.SmsVerifyRequest;
import com.examsystem.modules.auth.dto.SmsVerifyResponse;
import com.examsystem.modules.auth.dto.UnbindMiniProgramRequest;
import com.examsystem.modules.organization.entity.Employee;
import com.examsystem.modules.organization.repository.EmployeeRepository;
import com.examsystem.security.AuthenticationPolicy;
import com.examsystem.security.EmployeePrincipal;
import com.examsystem.security.SecurityUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class AuthService {

    private final EmployeeRepository employeeRepository;
    private final FieldCipher fieldCipher;
    private final SessionService sessionService;
    private final SmsVerificationService smsVerificationService;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;
    private final WechatOpenIdResolver wechatOpenIdResolver;
    private final AuthenticationPolicy policy;
    private final String dummyHash;
    private final int maxFailedAttempts;
    private final int lockDurationMinutes;

    public AuthService(
            EmployeeRepository employeeRepository,
            FieldCipher fieldCipher,
            SessionService sessionService,
            SmsVerificationService smsVerificationService,
            PasswordEncoder passwordEncoder,
            AuditService auditService,
            WechatOpenIdResolver wechatOpenIdResolver,
            AuthenticationPolicy policy,
            @Value("${exam.security.max-failed-attempts:5}") int maxFailedAttempts,
            @Value("${exam.security.lock-duration-minutes:15}") int lockDurationMinutes
    ) {
        this.employeeRepository = employeeRepository;
        this.fieldCipher = fieldCipher;
        this.sessionService = sessionService;
        this.smsVerificationService = smsVerificationService;
        this.passwordEncoder = passwordEncoder;
        this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
        this.auditService = auditService;
        this.wechatOpenIdResolver = wechatOpenIdResolver;
        this.policy = policy;
        this.maxFailedAttempts = maxFailedAttempts;
        this.lockDurationMinutes = lockDurationMinutes;
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public LoginResponse login(LoginRequest request) {
        Employee employee = employeeRepository.findLockedByEmployeeNo(request.employeeNo().trim()).orElse(null);
        boolean matches = passwordEncoder.matches(request.password(),
                employee == null ? dummyHash : employee.getPasswordHash());
        Instant now = Instant.now();
        if (employee == null || !"active".equals(employee.getStatus()) || policy.demoPassword(request.password())
                || (employee.getLockedUntil() != null && employee.getLockedUntil().isAfter(now)) || !matches) {
            if (employee != null && "active".equals(employee.getStatus())
                    && (employee.getLockedUntil() == null || !employee.getLockedUntil().isAfter(now))) {
                employee.registerLoginFailure(now, maxFailedAttempts, lockDurationMinutes);
            }
            throw BusinessException.of(ErrorCode.AUTH_INVALID_CREDENTIALS, "工号或密码错误，或账号暂不可用", 401);
        }
        employee.clearLoginFailures();
        if ("adminWeb".equals(request.clientType()) && !employee.isAdmin()) {
            throw BusinessException.of(ErrorCode.SEC_FORBIDDEN, "需要管理员权限", 403);
        }
        String openId = "miniProgram".equals(request.clientType()) ? wechatOpenIdResolver.resolve(request.code()) : null;
        SessionService.Session session = SessionService.Session.fromLogin(employee.getId(), request.clientType(), openId);
        String token = "sess_" + UUID.randomUUID();
        sessionService.storeSession(token, session);
        return new LoginResponse(toSessionDto(employee, session), token);
    }

    // Called outside the account transaction, so neither the audit append nor a delay holds an employee lock.
    public void auditLoginFailure(String employeeNo, ErrorCode cause) {
        Employee target = employeeRepository.findByEmployeeNo(employeeNo.trim()).orElse(null);
        String reason = target == null ? "凭据不匹配" : !"active".equals(target.getStatus()) ? "账号停用"
                : target.getLockedUntil() != null && target.getLockedUntil().isAfter(Instant.now())
                ? "账号锁定" : "凭据不匹配";
        auditService.logAs(null, "anonymous", "auth.login", "Employee", target == null ? null : target.getId(),
                "failure", cause == ErrorCode.AUTH_INVALID_CREDENTIALS ? reason : cause.name());
    }

    public void auditLoginSuccess(SessionDto session) {
        auditService.logAs(session.employeeId(), session.isAdmin() ? "admin" : "employee", "auth.login",
                "Employee", session.employeeId(), "success", "凭据验证通过");
    }

    public SessionDto getCurrentSession() {
        EmployeePrincipal principal = SecurityUtils.getCurrentPrincipal();
        if (principal == null) {
            throw BusinessException.of(ErrorCode.AUTH_SESSION_EXPIRED, "会话已过期", 401);
        }
        Employee employee = employeeRepository.findById(principal.getEmployeeId())
                .orElseThrow(() -> BusinessException.of(ErrorCode.AUTH_SESSION_EXPIRED, "会话已过期", 401));
        return toSessionDto(employee, principal.session());
    }

    @Transactional
    public void changePassword(ChangePasswordRequest request) {
        EmployeePrincipal principal = SecurityUtils.getCurrentPrincipal();
        if (principal == null) {
            throw BusinessException.of(ErrorCode.AUTH_SESSION_EXPIRED, "会话已过期", 401);
        }
        Employee employee = employeeRepository.findLockedById(principal.getEmployeeId())
                .orElseThrow(() -> BusinessException.of(ErrorCode.AUTH_SESSION_EXPIRED, "会话已过期", 401));

        if (!passwordEncoder.matches(request.currentPassword(), employee.getPasswordHash())) {
            throw BusinessException.of(ErrorCode.AUTH_INVALID_CREDENTIALS, "当前密码错误", 401);
        }
        if (request.currentPassword().equals(request.newPassword())) {
            throw BusinessException.of(ErrorCode.AUTH_PASSWORD_POLICY_VIOLATION, "新密码须与原密码不同", 422);
        }
        validatePasswordPolicy(request.newPassword(), employee.getEmployeeNo(), employee.getPhone());

        employee.setPasswordHash(passwordEncoder.encode(request.newPassword()));
        employee.setMustChangePassword(false);
        employee.clearLoginFailures();
        employeeRepository.save(employee);

        sessionService.invalidateOtherSessions(employee.getId(), principal.getSessionToken());
        auditService.log("password.change", "Employee", employee.getId(), null,
                Map.of("otherSessionsRevoked", true), "本人修改密码");
    }

    public void logout() {
        EmployeePrincipal principal = SecurityUtils.getCurrentPrincipal();
        if (principal != null && principal.getSessionToken() != null) {
            sessionService.invalidateSession(principal.getSessionToken());
        }
    }

    public void sendSms(SmsSendRequest request) {
        String target = null;
        try {
            if (!"resetPassword".equals(request.purpose())) {
                assertArchivePhoneMatches(request.phone());
            }
            target = activePhoneOwner(request.phone());
            smsVerificationService.sendCode(request.phone(), request.purpose(), target);
        } catch (BusinessException ex) {
            auditSms("sms.send", target, "failure", ex.getCode().name());
            throw ex;
        }
        auditSms("sms.send", target, target == null ? "failure" : "success", request.purpose());
    }

    public SmsVerifyResponse verifySms(SmsVerifyRequest request) {
        String target = null;
        SmsVerificationService.VerificationResult result;
        try {
            if (!"resetPassword".equals(request.purpose())) {
                assertArchivePhoneMatches(request.phone());
            }
            target = activePhoneOwner(request.phone());
            result = smsVerificationService.verifyCode(request.phone(), request.code(), request.purpose(), target);
        } catch (BusinessException ex) {
            auditSms("sms.verify", target, "failure", request.purpose());
            throw ex;
        }
        auditSms("sms.verify", target, "success", request.purpose());
        return new SmsVerifyResponse(result.verificationToken(), result.expiresAt());
    }

    private String activePhoneOwner(String phone) {
        return employeeRepository.findByPhoneLookup(fieldCipher.phoneIndex(phone))
                .filter(employee -> "active".equals(employee.getStatus()))
                .filter(employee -> !policy.demoPhone(employee.getId(), phone))
                .map(Employee::getId).orElse(null);
    }

    private void auditSms(String action, String target, String outcome, String reason) {
        EmployeePrincipal actor = SecurityUtils.getCurrentPrincipal();
        auditService.logAs(actor == null ? null : actor.getEmployeeId(),
                actor == null ? "anonymous" : actor.isAdmin() ? "admin" : "employee",
                action, "Employee", target, outcome, reason);
    }

    @Transactional
    public SessionDto passwordReset(PasswordResetRequest request) {
        Employee employee = employeeRepository.findLockedByEmployeeNo(request.employeeNo().trim())
                .filter(target -> !policy.demoPhone(target.getId(), target.getPhone()))
                .filter(target -> "active".equals(target.getStatus())).orElse(null);
        smsVerificationService.consumeVerificationToken(request.verificationToken(),
                employee == null ? null : employee.getPhone(), "resetPassword", employee == null ? null : employee.getId());
        if (employee == null) {
            throw SmsVerificationService.invalidCode();
        }
        validatePasswordPolicy(request.newPassword(), employee.getEmployeeNo(), employee.getPhone());
        employee.setPasswordHash(passwordEncoder.encode(request.newPassword()));
        employee.setMustChangePassword(false);
        employee.clearLoginFailures();
        sessionService.invalidateAllSessions(employee.getId());
        return toSessionDto(employee, null);
    }

    public void auditReset(SessionDto session) {
        if (session == null) {
            auditService.logAs(null, "anonymous", "password.reset", "Employee", null, "failure", "短信找回失败");
        } else {
            auditService.logAs(session.employeeId(), session.isAdmin() ? "admin" : "employee", "password.reset",
                    "Employee", session.employeeId(), "success", "短信找回，已撤销原会话");
        }
    }

    @Transactional
    public void bindMiniProgram(BindMiniProgramRequest request) {
        EmployeePrincipal principal = SecurityUtils.getCurrentPrincipal();
        if (principal == null) {
            throw BusinessException.of(ErrorCode.AUTH_SESSION_EXPIRED, "会话已过期", 401);
        }

        Employee employee = employeeRepository.findLockedById(principal.getEmployeeId())
                .filter(target -> "active".equals(target.getStatus()))
                .orElseThrow(() -> BusinessException.of(ErrorCode.AUTH_SESSION_EXPIRED, "会话已过期", 401));
        smsVerificationService.consumeVerificationToken(request.verificationToken(), employee.getPhone(),
                "bindMiniProgram", employee.getId());
        String openId = wechatOpenIdResolver.resolve(request.code());
        if (!principal.session().matchesWechat(openId)) {
            throw BusinessException.of(ErrorCode.AUTH_WECHAT_REQUIRED, "当前微信身份已变更，请重新登录", 403);
        }
        if (openId.equals(employee.getMiniProgramOpenId())) {
            return;
        }
        if (employee.getMiniProgramOpenId() != null && !employee.getMiniProgramOpenId().isBlank()) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "请先解除当前微信绑定", 422);
        }
        employeeRepository.findByMiniProgramOpenId(openId)
                .filter(existing -> !existing.getId().equals(employee.getId()))
                .ifPresent(existing -> {
                    throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "该微信已绑定其他账号", 422);
                });

        employee.setMiniProgramOpenId(openId);
        employeeRepository.save(employee);

        auditService.log(
                "miniProgram.bind",
                "Employee",
                employee.getId(),
                Map.of("miniProgramBound", false),
                Map.of("miniProgramBound", true),
                "短信验证绑定"
        );
    }

    @Transactional
    public void unbindMiniProgram(UnbindMiniProgramRequest request) {
        EmployeePrincipal principal = SecurityUtils.getCurrentPrincipal();
        if (principal == null) {
            throw BusinessException.of(ErrorCode.AUTH_SESSION_EXPIRED, "会话已过期", 401);
        }

        Employee employee = employeeRepository.findLockedById(principal.getEmployeeId())
                .filter(target -> "active".equals(target.getStatus()))
                .orElseThrow(() -> BusinessException.of(ErrorCode.AUTH_SESSION_EXPIRED, "会话已过期", 401));
        smsVerificationService.consumeVerificationToken(request.verificationToken(), employee.getPhone(),
                "unbindMiniProgram", employee.getId());
        if (employee.getMiniProgramOpenId() == null || employee.getMiniProgramOpenId().isBlank()) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "当前账号未绑定微信", 422);
        }

        employee.setMiniProgramOpenId(null);
        employeeRepository.save(employee);
        sessionService.invalidateAllSessions(employee.getId());
        auditService.log(
                "miniProgram.unbind",
                "Employee",
                employee.getId(),
                Map.of("miniProgramBound", true),
                Map.of("miniProgramBound", false),
                "短信验证解绑"
        );
    }

    public Map<String, Object> resolveOpenId(ResolveOpenIdRequest request) {
        EmployeePrincipal principal = SecurityUtils.requirePrincipal();
        String openId = wechatOpenIdResolver.resolve(request.code());
        if (!principal.session().matchesWechat(openId)) {
            throw BusinessException.of(ErrorCode.AUTH_WECHAT_REQUIRED, "当前微信身份已变更，请重新登录", 403);
        }
        return Map.of("openId", openId);
    }

    private void validatePasswordPolicy(String password, String employeeNo, String phone) {
        PasswordPolicy.validate(password, employeeNo, phone);
        if (policy.demoPassword(password) || Set.of("password1", "password123", "password123!", "qwerty123", "abc12345", "12345678a!",
                "welcome1", "welcome123", "p@ssw0rd", "admin123", "admin@123").contains(password.toLowerCase(Locale.ROOT))) {
            throw BusinessException.of(ErrorCode.AUTH_PASSWORD_POLICY_VIOLATION, "请勿使用常见弱口令", 422);
        }
    }

    private SessionDto toSessionDto(Employee employee, SessionService.Session session) {
        boolean admin = employee.isAdmin() && (session == null || "adminWeb".equals(session.clientType()));
        List<String> roles = new ArrayList<>();
        roles.add("employee");
        if (admin) {
            roles.add("admin");
        }
        if (admin && employee.isHasOutageDisposition()) {
            roles.add("outageDisposition");
        }
        return new SessionDto(
                employee.getId(),
                employee.getEmployeeNo(),
                employee.getDisplayName(),
                roles,
                admin,
                admin && employee.isHasOutageDisposition(),
                employee.isMustChangePassword(),
                employee.getMiniProgramOpenId() != null && !employee.getMiniProgramOpenId().isBlank(),
                session != null && session.matchesWechat(employee.getMiniProgramOpenId()),
                maskPhone(employee.getPhone())
        );
    }

    private void assertArchivePhoneMatches(String phone) {
        EmployeePrincipal principal = SecurityUtils.getCurrentPrincipal();
        if (principal == null) {
            throw BusinessException.of(ErrorCode.AUTH_SESSION_EXPIRED, "会话已过期", 401);
        }
        if (!"miniProgram".equals(principal.session().clientType()) || principal.isMustChangePassword()) {
            throw BusinessException.of(ErrorCode.SEC_FORBIDDEN, "请在小程序完成首次改密后操作", 403);
        }
        Employee employee = employeeRepository.findById(principal.getEmployeeId())
                .orElseThrow(() -> BusinessException.of(ErrorCode.AUTH_SESSION_EXPIRED, "会话已过期", 401));
        if (employee.getPhone() == null || employee.getPhone().isBlank()
                || policy.demoPhone(employee.getId(), employee.getPhone())) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "档案未登记手机号，请联系管理员维护后再绑定", 422);
        }
        if (!employee.getPhone().equals(phone)) {
            throw BusinessException.of(ErrorCode.AUTH_INVALID_CREDENTIALS, "手机号不匹配", 401);
        }
    }

    private String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return null;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
