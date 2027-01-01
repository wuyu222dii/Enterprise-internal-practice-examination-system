package com.examsystem;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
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
    void importPreviewChecksRowsAndRejectsStaleConfirmation() throws Exception {
        String auth = "Bearer " + adminToken;
        var template = mockMvc.perform(get("/employees/import/template").header("Authorization", auth))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        var bytes = new ByteArrayOutputStream();
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(template))) {
            for (int i = 1; i <= 2; i++) {
                var row = workbook.getSheetAt(0).createRow(i);
                var values = List.of("000371", "导入员工", "/总公司", "13911110000");
                for (int col = 0; col < values.size(); col++) row.createCell(col).setCellValue(values.get(col));
                row.createCell(values.size()).setBlank();
            }
            workbook.write(bytes);
        }
        var file = new MockMultipartFile("file", "employees.xlsx", null, bytes.toByteArray());
        var tokens = new String[2];
        for (int i = 0; i < tokens.length; i++) {
            var preview = mockMvc.perform(multipart("/employees/import/preview").file(file).header("Authorization", auth))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.validCount").value(1))
                    .andExpect(jsonPath("$.data.skippedRows[0].row").value(3)).andReturn();
            tokens[i] = objectMapper.readTree(preview.getResponse().getContentAsByteArray()).at("/data/previewToken").asText();
        }
        mockMvc.perform(multipart("/employees/import").file(file).header("Authorization", auth))
                .andExpect(status().isConflict());
        var result = mockMvc.perform(multipart("/employees/import").file(file).header("Authorization", auth)
                        .param("previewToken", tokens[0]))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.importedCount").value(1)).andReturn();
        String batch = objectMapper.readTree(result.getResponse().getContentAsByteArray()).at("/data/batchId").asText();
        mockMvc.perform(multipart("/employees/import").file(file).header("Authorization", auth)
                        .param("previewToken", tokens[0]))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.batchId").value(batch));
        mockMvc.perform(multipart("/employees/import").file(file).header("Authorization", auth)
                        .param("previewToken", tokens[1]))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("IMP_PREVIEW_STALE"));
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
