package com.examsystem;

import com.examsystem.common.BusinessException;
import com.examsystem.modules.auth.WechatOpenIdResolver;
import com.examsystem.modules.organization.entity.Employee;
import com.examsystem.modules.organization.repository.EmployeeRepository;
import com.examsystem.security.AuthenticationPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EmployeeRepository employeeRepository;

    @BeforeEach
    void ensureAdminPasswordChanged() throws Exception {
        TestAuthHelper.loginAdmin(mockMvc, objectMapper);
    }

    @Test
    void loginWithValidCredentialsReturnsSession() throws Exception {
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "employeeNo": "ADMIN001",
                                  "password": "Admin@12345",
                                  "clientType": "adminWeb"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.session.employeeNo").value("ADMIN001"))
                .andExpect(jsonPath("$.data.session.isAdmin").value(true))
                .andExpect(jsonPath("$.data.session.mustChangePassword").value(false))
                .andExpect(jsonPath("$.data.token").isNotEmpty())
                .andExpect(jsonPath("$.meta.requestId").isNotEmpty());
    }

    @Test
    void loginWithInvalidCredentialsReturns401() throws Exception {
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "employeeNo": "ADMIN001",
                                  "password": "wrong-password",
                                  "clientType": "adminWeb"
                                }
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("AUTH_INVALID_CREDENTIALS"));
    }

    @Test
    void weakPasswordIsRejectedByPolicy() throws Exception {
        String token = TestAuthHelper.loginAdmin(mockMvc, objectMapper);
        mockMvc.perform(post("/auth/change-password")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"currentPassword":"Admin@12345","newPassword":"password"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("AUTH_PASSWORD_POLICY_VIOLATION"));
    }

    @Test
    void changePasswordClearsMustChangeFlag() throws Exception {
        String token = TestAuthHelper.loginAdmin(mockMvc, objectMapper);

        mockMvc.perform(get("/auth/session")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.session.mustChangePassword").value(false));
    }

    @Test
    void protectedEndpointWithoutTokenReturns401() throws Exception {
        mockMvc.perform(get("/departments"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void smsPasswordResetFlow() throws Exception {
        Employee admin = employeeRepository.findByEmployeeNo("ADMIN001").orElseThrow();
        String phone = "13900001236";
        admin.setPhone(phone);
        employeeRepository.save(admin);
        mockMvc.perform(post("/auth/sms/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phone":"%s","purpose":"resetPassword"}
                                """.formatted(phone)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/auth/sms/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phone":"%s","purpose":"resetPassword"}
                                """.formatted(phone)))
                .andExpect(status().isTooManyRequests());

        var verifyResult = mockMvc.perform(post("/auth/sms/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phone":"%s","code":"123456","purpose":"resetPassword"}
                                """.formatted(phone)))
                .andExpect(status().isOk())
                .andReturn();

        String token = objectMapper.readTree(verifyResult.getResponse().getContentAsString())
                .path("data").path("verificationToken").asText();

        mockMvc.perform(post("/auth/password-reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "employeeNo": "EXAM001",
                                  "verificationToken": "%s",
                                  "newPassword": "Admin@12345"
                                }
                                """.formatted(token)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void wechatRequiresCredentialsUnlessMockIsExplicitAndLocal() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("local");
        assertThatThrownBy(() -> new WechatOpenIdResolver(environment, false, "app", "").resolve("code"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("未正确配置");
        environment.setActiveProfiles("prod", "local");
        assertThatThrownBy(() -> new WechatOpenIdResolver(environment, true, "", "").resolve("code"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("未正确配置");
        assertThatThrownBy(() -> new AuthenticationPolicy(environment)).hasMessageContaining("mock");
        environment.setProperty("exam.sms.provider", "tencent");
        assertThatThrownBy(() -> new AuthenticationPolicy(environment)).hasMessageContaining("EXAM_GATEWAY_KEY");
        environment.setProperty("exam.security.gateway-key", java.util.Base64.getEncoder().encodeToString(new byte[32]));
        AuthenticationPolicy policy = new AuthenticationPolicy(environment);
        assertThat(policy.demoPassword("Admin@123")).isTrue();
        assertThat(policy.demoPassword("Admin@12345")).isTrue();
        assertThat(policy.demoPhone("emp_admin", "13800000001")).isTrue();
        assertThat(policy.demoPhone("emp_admin", "13900000001")).isFalse();
        assertThat(policy.demoPhone("other", "13800000001")).isFalse();
    }

    @Test
    void miniProgramBindUnbindAndOpenId() throws Exception {
        String token = TestAuthHelper.loginMini(mockMvc, objectMapper, "ADMIN001", "wx-mock-code");
        Employee admin = employeeRepository.findByEmployeeNo("ADMIN001").orElseThrow();
        admin.setPhone("13900001234");
        employeeRepository.save(admin);

        mockMvc.perform(get("/exams/tasks").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("AUTH_WECHAT_REQUIRED"));
        mockMvc.perform(post("/auth/sms/send")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phone":"13900001234","purpose":"bindMiniProgram"}
                                """))
                .andExpect(status().isOk());
        var verifyBind = mockMvc.perform(post("/auth/sms/verify")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phone":"13900001234","code":"123456","purpose":"bindMiniProgram"}
                                """))
                .andExpect(status().isOk())
                .andReturn();
        String bindToken = objectMapper.readTree(verifyBind.getResponse().getContentAsString())
                .path("data").path("verificationToken").asText();

        var openIdResult = mockMvc.perform(post("/auth/mini-program/openid")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"wx-mock-code\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String openId = objectMapper.readTree(openIdResult.getResponse().getContentAsString())
                .path("data").path("openId").asText();

        mockMvc.perform(post("/auth/mini-program/bind")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"verificationToken":"%s","code":"wx-mock-code","miniProgramOpenId":"untrusted"}
                                """.formatted(bindToken)))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(post("/auth/mini-program/bind")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"verificationToken":"%s","code":"wx-mock-code"}
                                """.formatted(bindToken)))
                .andExpect(status().isOk());
        assertThat(employeeRepository.findById(admin.getId()).orElseThrow().getMiniProgramOpenId())
                .isNotBlank().isEqualTo(openId);

        mockMvc.perform(get("/auth/session")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.session.miniProgramBound").value(true))
                .andExpect(jsonPath("$.data.session.isAdmin").value(false))
                .andExpect(jsonPath("$.data.session.wechatMatched").value(true));
        mockMvc.perform(get("/exams/tasks").header("X-Exam-Entry", "public").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mockMvc.perform(get("/departments").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/exams/locate").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
        String other = TestAuthHelper.loginMini(mockMvc, objectMapper, "ADMIN001", "another-wechat");
        mockMvc.perform(get("/practice/banks").header("Authorization", "Bearer " + other))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("AUTH_WECHAT_REQUIRED"));

        // The SMS cooldown spans purposes. A changed archive number must be verified afresh.
        admin = employeeRepository.findByEmployeeNo("ADMIN001").orElseThrow();
        admin.setPhone("13900001235");
        employeeRepository.save(admin);
        mockMvc.perform(post("/auth/sms/send")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phone":"13900001235","purpose":"unbindMiniProgram"}
                                """))
                .andExpect(status().isOk());
        var verifyUnbind = mockMvc.perform(post("/auth/sms/verify")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phone":"13900001235","code":"123456","purpose":"unbindMiniProgram"}
                                """))
                .andExpect(status().isOk())
                .andReturn();
        String unbindToken = objectMapper.readTree(verifyUnbind.getResponse().getContentAsString())
                .path("data").path("verificationToken").asText();

        mockMvc.perform(post("/auth/mini-program/unbind")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"verificationToken\":\"" + unbindToken + "\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/auth/session")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
        assertThat(employeeRepository.findById(admin.getId()).orElseThrow().getMiniProgramOpenId()).isNull();
    }

    @Test
    void bindSmsWithoutArchivePhoneReturns422() throws Exception {
        String token = TestAuthHelper.loginMini(mockMvc, objectMapper, "EXAM001", "unbound");
        Employee examUser = employeeRepository.findByEmployeeNo("EXAM001").orElseThrow();
        examUser.setPhone(null);
        employeeRepository.save(examUser);
        mockMvc.perform(post("/auth/sms/send")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phone":"17778776531","purpose":"bindMiniProgram"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
    }
}
