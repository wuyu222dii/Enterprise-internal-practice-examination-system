package com.examsystem.security;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.modules.auth.SessionService.Session;
import com.examsystem.modules.auth.SessionService;
import com.examsystem.modules.organization.entity.Employee;
import com.examsystem.modules.organization.repository.EmployeeRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

import java.io.IOException;
import java.time.Instant;
import java.util.Set;
import java.util.regex.Pattern;

@Component
public class TokenAuthenticationFilter extends OncePerRequestFilter {
    private static final String BEARER = "Bearer ";
    private static final Pattern REMINDERS = Pattern.compile("(GET|POST) /reminders/exm_[A-Za-z0-9_-]+");
    private static final Pattern ADMIN = Pattern.compile("/(admin|departments|employees|import|question-banks"
            + "|categories|knowledge-points|questions|question-versions|actuator)(/.*)?");
    private static final Set<String> ACCOUNT = Set.of("GET /auth/session", "POST /auth/login", "POST /auth/logout",
            "POST /auth/change-password", "POST /auth/sms/send", "POST /auth/sms/verify", "POST /auth/password-reset");
    private static final Set<String> WECHAT = Set.of("POST /auth/mini-program/bind", "POST /auth/mini-program/unbind",
            "POST /auth/mini-program/openid");
    private static final Pattern EXAM_READ = Pattern.compile("GET /(exams/(tasks|records|exm_[A-Za-z0-9_-]+)"
            + "|attempts/[A-Za-z0-9_-]+/result)");
    private static final Pattern STUDY = Pattern.compile(
            "GET /practice/(report|banks|banks/[A-Za-z0-9_-]+/taxonomy|sessions/[A-Za-z0-9_-]+(/review)?|wrong-book|records)"
            + "|POST /practice/sessions(/[A-Za-z0-9_-]+/(answers|finish|abandon))?"
            + "|GET /mock/(banks|attempts/[A-Za-z0-9_-]+(/(paper|result))?|records)"
            + "|POST /mock/attempts(/[A-Za-z0-9_-]+/(submit|abandon))?"
            + "|PUT /mock/attempts/[A-Za-z0-9_-]+/answers/[A-Za-z0-9_-]+");

    private final SessionService sessionService;
    private final EmployeeRepository employeeRepository;
    private final HandlerExceptionResolver resolver;
    private final AuthenticationPolicy policy;

    public TokenAuthenticationFilter(SessionService sessionService, EmployeeRepository employeeRepository,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver,
            AuthenticationPolicy policy) {
        this.policy = policy;
        this.resolver = resolver;
        this.sessionService = sessionService;
        this.employeeRepository = employeeRepository;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        try {
            boolean external = policy.publicEntry(request);
            String path = request.getRequestURI().substring(request.getContextPath().length());
            String action = request.getMethod() + " " + path;
            boolean mobileRoute = isMobileRoute(action);
            if (external && !mobileRoute) {
                throw forbidden();
            }
            authenticateIfPresent(request, external, mobileRoute, action, path);
        } catch (BusinessException ex) {
            resolver.resolveException(request, response, null, ex);
            return;
        }
        filterChain.doFilter(request, response);
    }

    private static boolean isMobileRoute(String action) {
        return ACCOUNT.contains(action) || WECHAT.contains(action) || REMINDERS.matcher(action).matches()
                || EXAM_READ.matcher(action).matches() || STUDY.matcher(action).matches();
    }

    private void authenticateIfPresent(HttpServletRequest request, boolean external, boolean mobileRoute,
                                       String action, String path) {
        String authorization = request.getHeader("Authorization");
        if (authorization == null || !authorization.startsWith(BEARER)) {
            return;
        }
        String token = authorization.substring(BEARER.length()).trim();
        Session session = sessionService.getSession(token).orElse(null);
        if (session == null) {
            return;
        }
        Employee employee = employeeRepository.findById(session.employeeId()).orElse(null);
        if (employee == null || !"active".equals(employee.getStatus())
                || (employee.getLockedUntil() != null && employee.getLockedUntil().isAfter(Instant.now()))) {
            return;
        }
        authenticate(request, token, session, employee);
        enforceAccess(session, employee, external, mobileRoute, action, path);
    }

    private void authenticate(HttpServletRequest request, String token, Session session, Employee employee) {
        boolean admin = "adminWeb".equals(session.clientType()) && employee.isAdmin();
        EmployeePrincipal principal = new EmployeePrincipal(session, employee.getEmployeeNo(), employee.getDisplayName(),
                admin, admin && employee.isHasOutageDisposition(), employee.isMustChangePassword(), true, token);
        var authentication = new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
        authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    private void enforceAccess(Session session, Employee employee, boolean external, boolean mobileRoute,
                               String action, String path) {
        if (external && !"miniProgram".equals(session.clientType())) throw forbidden();
        if ("adminWeb".equals(session.clientType()) && !employee.isAdmin()) throw forbidden();
        if (ACCOUNT.contains(action)) return;
        if (employee.isMustChangePassword()) {
            throw BusinessException.of(ErrorCode.AUTH_PASSWORD_CHANGE_REQUIRED, "请先修改密码", 403);
        }
        switch (session.clientType()) {
            case "miniProgram" -> {
                if (!mobileRoute) throw forbidden();
                if (!WECHAT.contains(action) && !session.matchesWechat(employee.getMiniProgramOpenId())) {
                    throw BusinessException.of(ErrorCode.AUTH_WECHAT_REQUIRED, "请先完成当前微信身份绑定", 403);
                }
            }
            case "examWeb" -> {
                if (!path.startsWith("/exams/") && !path.startsWith("/attempts/")) throw forbidden();
            }
            case "adminWeb" -> {
                if (!ADMIN.matcher(path).matches()) {
                    throw forbidden();
                }
            }
            default -> throw forbidden();
        }
    }

    private static BusinessException forbidden() {
        return BusinessException.of(ErrorCode.SEC_FORBIDDEN, "当前入口或会话无权访问", 403);
    }
}
