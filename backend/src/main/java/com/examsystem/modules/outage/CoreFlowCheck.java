package com.examsystem.modules.outage;

import com.examsystem.common.IdGenerator;
import com.examsystem.modules.auth.AuthService;
import com.examsystem.modules.auth.SessionService;
import com.examsystem.modules.auth.dto.LoginRequest;
import com.examsystem.modules.exam.ExamAttemptService;
import com.examsystem.modules.exam.ExamOpeningService;
import com.examsystem.modules.exam.ExamPaperService;
import com.examsystem.modules.exam.dto.SaveAnswerRequest;
import com.examsystem.security.EmployeePrincipal;
import jakarta.persistence.EntityManager;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.util.List;
import java.util.UUID;

/** One private, rollback-only transaction. Never take over an employee's identity or write to a real paper. */
@Component
@ConditionalOnProperty(name = "exam.outage.probe-enabled", havingValue = "true")
public class CoreFlowCheck {
    private final JdbcTemplate jdbc;
    private final EntityManager entityManager;
    private final AuthService auth;
    private final SessionService sessions;
    private final ExamOpeningService opening;
    private final ExamAttemptService attempts;
    private final ExamPaperService papers;
    // A stable key per process keeps the probe from evicting every live exam from the rules cache.
    private final String id = IdGenerator.newId("probe");
    private final String password = UUID.randomUUID().toString();
    private final String passwordHash;

    public CoreFlowCheck(JdbcTemplate jdbc, EntityManager entityManager, AuthService auth,
                         SessionService sessions, ExamAttemptService attempts, ExamPaperService papers,
                         ExamOpeningService opening, PasswordEncoder encoder) {
        this.jdbc = jdbc;
        this.entityManager = entityManager;
        this.auth = auth;
        this.sessions = sessions;
        this.attempts = attempts;
        this.opening = opening;
        this.papers = papers;
        this.passwordHash = encoder.encode(password);
    }

    @Transactional(timeout = 5)
    public void verify() {
        TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        jdbc.update("""
                INSERT INTO employees(id, employee_no, display_name, department_id, password_hash, must_change_password)
                SELECT ?, ?, '健康检查', id, ?, false FROM departments ORDER BY id LIMIT 1
                """, id, id, passwordHash);
        String token = auth.login(new LoginRequest(id, password, "examWeb", null)).token();
        var previous = SecurityContextHolder.getContext();
        try {
            var session = sessions.getSession(token).orElseThrow();
            if (!id.equals(session.employeeId())) throw new IllegalStateException("Probe session mismatch");
            var principal = new EmployeePrincipal(session, id, id, false, false, false, true, token);
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
            SecurityContextHolder.setContext(context);
            verifyPaper();
        } finally {
            SecurityContextHolder.setContext(previous);
            sessions.invalidateSession(token);
        }
    }

    private void verifyPaper() {
        // A fresh installation with no questions cannot have any published papers.
        if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM question_versions)", Boolean.class))) return;
        jdbc.update("""
                INSERT INTO exams(id, title, lifecycle, published_version_id, created_by, stop_attempt_at)
                VALUES (?, '健康检查', 'openForAttempt', ?, ?, now() + interval '10 minutes')
                """, id, id, id);
        jdbc.update("""
                INSERT INTO exam_published_versions(id, exam_id, version_no, config_json, published_at)
                VALUES (?, ?, 1, '{"durationMinutes":5,"maxAttempts":1,"passingScore":1}', now())
                """, id, id);
        jdbc.update("""
                INSERT INTO exam_assignments(id, published_version_id, employee_id, employee_no_snapshot,
                    display_name_snapshot, department_path_snapshot) VALUES (?, ?, ?, ?, '健康检查', '/')
                """, id, id, id, id);
        jdbc.update("""
                INSERT INTO exam_rule_lines(id, published_version_id, line_order, filter_json, draw_count, score_per_question)
                SELECT ?, ?, 1, jsonb_build_object('candidateVersionIds', jsonb_build_array(id)), 1, 1
                FROM question_versions ORDER BY id LIMIT 1
                """, id, id);
        String attempt = (String) opening.startAttempt(id, id).get("attemptId");
        papers.getPaper(attempt);
        String item = jdbc.queryForObject("SELECT id FROM exam_paper_items WHERE exam_attempt_id=?", String.class, attempt);
        var saved = attempts.saveAnswer(attempt, item, new SaveAnswerRequest(List.of("A"), 1));
        entityManager.flush();
        entityManager.clear();
        if (!"saved".equals(saved.saveStatus()) || !(papers.getAttemptDetail(attempt).get("confirmedAnswers")
                instanceof List<?> answers) || answers.size() != 1) {
            throw new IllegalStateException("Probe save was not readable");
        }
        attempts.submitOnce(attempt, id, "manual");
        entityManager.flush();
        if (!Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM exam_results WHERE exam_attempt_id=?)", Boolean.class, attempt))) {
            throw new IllegalStateException("Probe submission missing");
        }
    }
}
