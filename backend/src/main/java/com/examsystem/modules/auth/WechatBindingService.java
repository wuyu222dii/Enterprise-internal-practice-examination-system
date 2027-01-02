package com.examsystem.modules.auth;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.auth.dto.BindMiniProgramRequest;
import com.examsystem.modules.auth.dto.OpenIdResponse;
import com.examsystem.modules.auth.dto.ResolveOpenIdRequest;
import com.examsystem.modules.auth.dto.UnbindMiniProgramRequest;
import com.examsystem.modules.organization.entity.Employee;
import com.examsystem.modules.organization.repository.EmployeeRepository;
import com.examsystem.security.EmployeePrincipal;
import com.examsystem.security.SecurityUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

@Service
class WechatBindingService {

    private final EmployeeRepository employeeRepository;
    private final SmsVerificationService smsVerificationService;
    private final WechatOpenIdResolver wechatOpenIdResolver;
    private final SessionService sessionService;
    private final AuditService auditService;

    WechatBindingService(
            EmployeeRepository employeeRepository,
            SmsVerificationService smsVerificationService,
            WechatOpenIdResolver wechatOpenIdResolver,
            SessionService sessionService,
            AuditService auditService
    ) {
        this.employeeRepository = employeeRepository;
        this.smsVerificationService = smsVerificationService;
        this.wechatOpenIdResolver = wechatOpenIdResolver;
        this.sessionService = sessionService;
        this.auditService = auditService;
    }

    @Transactional
    public void bindMiniProgram(BindMiniProgramRequest request) {
        EmployeePrincipal principal = SecurityUtils.requirePrincipal();
        Employee employee = verifyOwner(principal, request.verificationToken(), "bindMiniProgram");
        String openId = requireMatchingOpenId(principal, request.code());
        if (openId.equals(employee.getMiniProgramOpenId())) {
            return;
        }
        if (employee.hasWechatBinding()) {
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
        Employee employee = verifyOwner(SecurityUtils.requirePrincipal(), request.verificationToken(), "unbindMiniProgram");
        if (!employee.hasWechatBinding()) {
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

    public OpenIdResponse resolveOpenId(ResolveOpenIdRequest request) {
        return new OpenIdResponse(requireMatchingOpenId(SecurityUtils.requirePrincipal(), request.code()));
    }

    private Employee verifyOwner(EmployeePrincipal principal, String verificationToken, String purpose) {
        Employee employee = employeeRepository.findLockedById(principal.getEmployeeId())
                .filter(target -> "active".equals(target.getStatus()))
                .orElseThrow(() -> BusinessException.of(ErrorCode.AUTH_SESSION_EXPIRED, "会话已过期", 401));
        smsVerificationService.consumeVerificationToken(verificationToken, employee.getPhone(), purpose, employee.getId());
        return employee;
    }

    private String requireMatchingOpenId(EmployeePrincipal principal, String code) {
        String openId = wechatOpenIdResolver.resolve(code);
        if (!principal.session().matchesWechat(openId)) {
            throw BusinessException.of(ErrorCode.AUTH_WECHAT_REQUIRED, "当前微信身份已变更，请重新登录", 403);
        }
        return openId;
    }
}
