package com.examsystem.modules.auth;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.PasswordPolicy;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.auth.dto.ChangePasswordRequest;
import com.examsystem.modules.auth.dto.LoginRequest;
import com.examsystem.modules.auth.dto.LoginResponse;
import com.examsystem.modules.auth.dto.PasswordResetRequest;
import com.examsystem.modules.auth.dto.SessionDto;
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

    private static final Set<String> COMMON_PASSWORDS = Set.of(
            "password1", "password123", "password123!", "qwerty123", "abc12345", "12345678a!",
            "welcome1", "welcome123", "p@ssw0rd", "admin123", "admin@123");

    private final EmployeeRepository employeeRepository;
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

    // Persist failed-login counters and lockouts even on a rejected login.
    @Transactional(noRollbackFor = BusinessException.class)
    public LoginResponse login(LoginRequest request) {
        Employee employee = employeeRepository.findLockedByEmployeeNo(request.employeeNo().trim()).orElse(null);
        boolean matches = passwordEncoder.matches(request.password(),
                employee == null ? dummyHash : employee.getPasswordHash());
        Instant now = Instant.now();
        boolean available = employee != null && "active".equals(employee.getStatus())
                && (employee.getLockedUntil() == null || !employee.getLockedUntil().isAfter(now));
        if (!available || policy.demoPassword(request.password()) || !matches) {
            if (available) {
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
        String reason = "凭据不匹配";
        if (target != null && !"active".equals(target.getStatus())) {
            reason = "账号停用";
        } else if (target != null && target.getLockedUntil() != null && target.getLockedUntil().isAfter(Instant.now())) {
            reason = "账号锁定";
        }
        auditService.logAs(null, "anonymous", "auth.login", "Employee", target == null ? null : target.getId(),
                "failure", cause == ErrorCode.AUTH_INVALID_CREDENTIALS ? reason : cause.name());
    }

    public void auditLoginSuccess(SessionDto session) {
        auditService.logAs(session.employeeId(), session.isAdmin() ? "admin" : "employee", "auth.login",
                "Employee", session.employeeId(), "success", "凭据验证通过");
    }

    public SessionDto getCurrentSession() {
        EmployeePrincipal principal = SecurityUtils.requirePrincipal();
        Employee employee = employeeRepository.findById(principal.getEmployeeId())
                .orElseThrow(() -> BusinessException.of(ErrorCode.AUTH_SESSION_EXPIRED, "会话已过期", 401));
        return toSessionDto(employee, principal.session());
    }

    @Transactional
    public void changePassword(ChangePasswordRequest request) {
        EmployeePrincipal principal = SecurityUtils.requirePrincipal();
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

    private void validatePasswordPolicy(String password, String employeeNo, String phone) {
        PasswordPolicy.validate(password, employeeNo, phone);
        if (policy.demoPassword(password) || COMMON_PASSWORDS.contains(password.toLowerCase(Locale.ROOT))) {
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
                employee.hasWechatBinding(),
                session != null && session.matchesWechat(employee.getMiniProgramOpenId()),
                employee.maskedPhone()
        );
    }
}
