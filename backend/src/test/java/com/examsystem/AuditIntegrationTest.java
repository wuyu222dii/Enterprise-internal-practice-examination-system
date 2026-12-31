package com.examsystem;

import com.examsystem.modules.audit.AuditService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuditIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AuditService audit;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private EntityManager entities;

    @Test
    void createEmployeeWritesAuditLog() throws Exception {
        String adminToken = TestAuthHelper.loginAdmin(mockMvc, new com.fasterxml.jackson.databind.ObjectMapper());
        String employeeNo = "AUDIT" + System.currentTimeMillis() % 100000;
        mockMvc.perform(post("/employees")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "employeeNo": "%s",
                                  "displayName": "审计测试员工",
                                  "departmentPath": "/总公司",
                                  "phone": "13900001119"
                                }
                                """.formatted(employeeNo)))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/admin/audit-logs?page=1&pageSize=20")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[*].actionType", hasItem("employee.create")))
                .andExpect(jsonPath("$.data.total").value(greaterThanOrEqualTo(1)));
    }

    @Test
    @Transactional
    void auditLogsRequireAdminAndRetainVerifiableHistoryAfterExpiry() throws Exception {
        mockMvc.perform(get("/admin/audit-logs"))
                .andExpect(status().isUnauthorized());

        audit.log("test.expired", "AuditLog", "expired", null, null, "expired prefix");
        entities.flush();
        long prefix = jdbc.queryForObject("SELECT last_seq FROM audit_chain_state WHERE id=1", Long.class);
        String anchor = jdbc.queryForObject("SELECT content_hash FROM audit_logs WHERE chain_seq=?", String.class, prefix);
        audit.log("test.boundary", "AuditLog", "boundary", null, Map.of("retained", true), "exact cutoff");
        entities.flush();
        entities.clear();
        assertThat(audit.verifyIntegrity()).containsEntry("valid", true);

        // Advance the retention cutoff instead of rewriting timestamps covered by the audit chain.
        Timestamp cutoff = jdbc.queryForObject("SELECT occurred_at FROM audit_logs WHERE chain_seq=?",
                Timestamp.class, prefix + 1);
        audit.expireBefore(cutoff.toInstant());
        entities.flush();
        entities.clear();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE chain_seq<=?", Integer.class, prefix)).isZero();
        assertThat(jdbc.queryForObject("SELECT anchor_hash FROM audit_chain_state WHERE id=1", String.class)).isEqualTo(anchor);
        assertThat(jdbc.queryForObject("SELECT action_type FROM audit_logs WHERE chain_seq=?", String.class, prefix + 1))
                .isEqualTo("test.boundary");
        assertThat(jdbc.queryForObject("SELECT action_type FROM audit_logs WHERE chain_seq=?", String.class, prefix + 2))
                .isEqualTo("retention.audit");

        audit.log("test.append", "AuditLog", "appended", null, null, "after expiry");
        entities.flush();
        entities.clear();
        assertThat(audit.verifyIntegrity()).containsEntry("valid", true).containsEntry("checkedCount", 3);

        String boundaryId = jdbc.queryForObject("SELECT id FROM audit_logs WHERE chain_seq=?", String.class, prefix + 1);
        entities.clear();
        assertThat(jdbc.update("UPDATE audit_logs SET reason='tampered' WHERE id=?", boundaryId)).isOne();
        assertThat(audit.verifyIntegrity()).containsEntry("valid", false)
                .containsEntry("firstBrokenId", boundaryId).containsEntry("repairAllowed", false);
    }
}
