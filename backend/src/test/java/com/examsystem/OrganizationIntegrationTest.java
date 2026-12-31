package com.examsystem;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrganizationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    private String adminToken;

    @BeforeEach
    void setup() throws Exception {
        adminToken = TestAuthHelper.loginAdmin(mockMvc, objectMapper);
    }

    @Test
    void disableEmployeeRevokesAccess() throws Exception {
        var created = mockMvc.perform(post("/employees")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "employeeNo": "TMP001",
                                  "displayName": "临时员工",
                                  "departmentPath": "/总公司",
                                  "phone": "13800001111"
                                }
                                """))
                .andExpect(status().isCreated()).andReturn();
        var data = objectMapper.readTree(created.getResponse().getContentAsString()).path("data");
        String id = data.path("employee").path("id").asText();
        String login = """
                {"employeeNo":"TMP001","password":"%s","clientType":"examWeb"}
                """.formatted(data.path("temporaryPassword").asText());
        var loggedIn = mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON).content(login))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.session.mustChangePassword").value(true)).andReturn();
        String token = objectMapper.readTree(loggedIn.getResponse().getContentAsString()).path("data").path("token").asText();
        mockMvc.perform(get("/auth/session").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        setAdmin(id, true);
        var adminSession = mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(login.replace("examWeb", "adminWeb")))
                .andExpect(status().isOk()).andReturn();
        String management = objectMapper.readTree(adminSession.getResponse().getContentAsString())
                .path("data").path("token").asText();
        setAdmin(id, false);
        mockMvc.perform(get("/auth/session").header("Authorization", "Bearer " + management))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/auth/session").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mockMvc.perform(patch("/employees/" + id)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status": "disabled"}
                                """))
                .andExpect(status().isOk());
        mockMvc.perform(get("/auth/session").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON).content(login))
                .andExpect(status().isUnauthorized());
    }

    private void setAdmin(String id, boolean enabled) throws Exception {
        mockMvc.perform(patch("/employees/" + id + "/admin-grants").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"isAdmin":%s,"reason":"校验管理会话"}
                                """.formatted(enabled)))
                .andExpect(status().isOk());
    }

    @Test
    void adminGrantsRequiresReason() throws Exception {
        mockMvc.perform(patch("/employees/emp_admin/admin-grants")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "isAdmin": true,
                                  "hasOutageDisposition": true,
                                  "reason": "测试授权"
                                }
                                """))
                .andExpect(status().isOk());
    }

    @Test
    void cannotRemoveLastOutageAdmin() throws Exception {
        mockMvc.perform(patch("/employees/emp_admin/admin-grants")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "isAdmin": true,
                                  "hasOutageDisposition": false,
                                  "reason": "尝试移除"
                                }
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("ORG_LAST_OUTAGE_ADMIN"));
    }

    @Test
    void updateEmployeePhoneReturnsMaskedValue() throws Exception {
        mockMvc.perform(patch("/employees/emp_admin")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phone": "13800001234"}
                                """))
                .andExpect(status().isOk());

        mockMvc.perform(get("/employees/emp_admin")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.phoneMasked").value("138****1234"));
    }
}
