package com.examsystem.modules.auth;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.protection.FieldCipher;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.auth.dto.SmsSendRequest;
import com.examsystem.modules.auth.dto.SmsVerifyRequest;
import com.examsystem.modules.auth.dto.SmsVerifyResponse;
import com.examsystem.modules.organization.entity.Employee;
import com.examsystem.modules.organization.repository.EmployeeRepository;
import com.examsystem.security.AuthenticationPolicy;
import com.examsystem.security.EmployeePrincipal;
import com.examsystem.security.SecurityUtils;
import org.springframework.stereotype.Service;

@Service
class SmsChallengeService {

    private final EmployeeRepository employeeRepository;
    private final FieldCipher fieldCipher;
    private final SmsVerificationService smsVerificationService;
    private final AuthenticationPolicy policy;
    private final AuditService auditService;

    SmsChallengeService(
            EmployeeRepository employeeRepository,
            FieldCipher fieldCipher,
            SmsVerificationService smsVerificationService,
            AuthenticationPolicy policy,
            AuditService auditService
    ) {
        this.employeeRepository = employeeRepository;
        this.fieldCipher = fieldCipher;
        this.smsVerificationService = smsVerificationService;
        this.policy = policy;
        this.auditService = auditService;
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

    private void assertArchivePhoneMatches(String phone) {
        EmployeePrincipal principal = SecurityUtils.requirePrincipal();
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
}
