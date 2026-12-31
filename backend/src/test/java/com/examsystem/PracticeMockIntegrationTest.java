package com.examsystem;

import com.examsystem.modules.auth.WechatOpenIdResolver;
import com.examsystem.modules.organization.repository.EmployeeRepository;
import com.examsystem.modules.practice.entity.WrongBookEntry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PracticeMockIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EmployeeRepository employees;

    @Autowired
    private WechatOpenIdResolver wechat;

    private String token;
    private String originalOpenId;

    @BeforeEach
    void loginBoundEmployee() throws Exception {
        var employee = employees.findByEmployeeNo("EXAM001").orElseThrow();
        originalOpenId = employee.getMiniProgramOpenId();
        employee.setMiniProgramOpenId(wechat.resolve("practice"));
        employees.save(employee);
        token = TestAuthHelper.loginMini(mockMvc, objectMapper, "EXAM001", "practice");
    }

    @AfterEach
    void restoreBinding() {
        var employee = employees.findByEmployeeNo("EXAM001").orElseThrow();
        employee.setMiniProgramOpenId(originalOpenId);
        employees.save(employee);
    }

    @Test
    void practiceSingleActiveSessionWrongBookMoveAndAbandonMutex() throws Exception {
        MvcResult created = mockMvc.perform(post("/practice/sessions")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"questionBankId":"qb_demo","mode":"random","questionCount":10}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String sessionId = objectMapper.readTree(created.getResponse().getContentAsString())
                .path("data").path("id").asText();

        mockMvc.perform(post("/practice/sessions")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"questionBankId":"qb_demo","mode":"random","questionCount":10}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PRA_SESSION_ALREADY_ACTIVE"));

        JsonNode items = objectMapper.readTree(created.getResponse().getContentAsString())
                .path("data").path("items");
        String versionId = items.get(0).path("questionVersionId").asText();

        MvcResult wrong = mockMvc.perform(post("/practice/sessions/" + sessionId + "/answers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"questionVersionId":"%s","answer":["A"]}
                                """.formatted(versionId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.isCorrect").value(false))
                .andReturn();
        mockMvc.perform(get("/practice/wrong-book?page=1&pageSize=20")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[?(@.questionVersionId == '%s')]".formatted(versionId)).isNotEmpty());

        String correctKey = objectMapper.readTree(wrong.getResponse().getContentAsString())
                .path("data").path("standardAnswer").get(0).asText();
        mockMvc.perform(post("/practice/sessions/" + sessionId + "/answers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"questionVersionId":"%s","answer":["%s"]}
                                """.formatted(versionId, correctKey)))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/practice/sessions/" + sessionId + "/abandon")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        JsonNode retry = objectMapper.readTree(mockMvc.perform(post("/practice/sessions")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"questionBankId":"qb_demo","mode":"wrongBook","questionCount":1}
                                """))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("data");
        mockMvc.perform(post("/practice/sessions/" + retry.path("id").asText() + "/answers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"questionVersionId":"%s","answer":["%s"]}
                                """.formatted(versionId, correctKey)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.isCorrect").value(true));
        mockMvc.perform(get("/practice/wrong-book?page=1&pageSize=20")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[?(@.questionVersionId == '%s')]".formatted(versionId)).isEmpty());

        mockMvc.perform(post("/practice/sessions/" + sessionId + "/finish")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    void mockSingleActiveAndAbandonBlocksTimeoutFinish() throws Exception {
        MvcResult created = mockMvc.perform(post("/mock/attempts")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"questionBankId":"qb_demo","questionCount":10,"durationMinutes":15}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        String attemptId = objectMapper.readTree(created.getResponse().getContentAsString())
                .path("data").path("id").asText();
        if (attemptId.isBlank()) {
            attemptId = objectMapper.readTree(created.getResponse().getContentAsString())
                    .path("data").path("attemptId").asText();
        }

        mockMvc.perform(post("/mock/attempts")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"questionBankId":"qb_demo","questionCount":10,"durationMinutes":15}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("SIM_ATTEMPT_ALREADY_ACTIVE"));

        mockMvc.perform(post("/mock/attempts/" + attemptId + "/abandon")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mockMvc.perform(post("/mock/attempts/" + attemptId + "/abandon")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("terminated"));
        mockMvc.perform(post("/mock/attempts/" + attemptId + "/submit")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("terminated"));
    }

    @Test
    void learningReportSeparatesUnansweredAndProtectsSmallGroups() throws Exception {
        String auth = "Bearer " + token;
        JsonNode attempt = objectMapper.readTree(mockMvc.perform(post("/mock/attempts")
                .header("Authorization", auth).header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"questionBankId":"qb_demo","questionCount":10,"durationMinutes":15}
                        """)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("data");
        String url = "/mock/attempts/" + attempt.path("attemptId").asText();
        String first = attempt.at("/paper/items/0/itemId").asText();
        mockMvc.perform(put(url + "/answers/" + first).header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"answer":["B"],"answerVersion":1}
                        """)).andExpect(status().isOk());
        mockMvc.perform(post(url + "/submit").header("Authorization", auth)
                .header("Idempotency-Key", UUID.randomUUID().toString())).andExpect(status().isOk());
        mockMvc.perform(get("/practice/report").header("Authorization", auth).header("X-Exam-Entry", "public"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.mock.answered").value(1))
                .andExpect(jsonPath("$.data.mock.unanswered").value(9));
        mockMvc.perform(get("/admin/learning/summary").header("Authorization", auth)).andExpect(status().isForbidden());
        mockMvc.perform(get("/admin/learning/summary").header("Authorization", "Bearer " + TestAuthHelper.loginAdmin(mockMvc, objectMapper)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.mock[0].suppressed").value(true))
                .andExpect(jsonPath("$.data.mock[0].accuracy").doesNotExist());
    }

    @Test
    void dueReviewsDoNotReopenClearedMistakes() {
        var item = new WrongBookEntry();
        var now = Instant.now();
        item.recordMistake(now);
        item.recordMistake(now);
        for (int interval : new int[]{1, 3, 7}) {
            item.recordCorrect(now);
            now = now.plus(interval, ChronoUnit.DAYS);
            assertThat(item.getReviewDueAt()).isEqualTo(now);
            assertThat(item.getStatus()).isEqualTo("cleared");
        }
        item.recordCorrect(now);
        assertThat(item.getReviewDueAt()).isNull();
    }

    @Test
    void sequentialPracticeContinuesFromLastQuestionAndRestartRoundResets() throws Exception {
        abandonActivePractice(token);

        MvcResult first = mockMvc.perform(post("/practice/sessions")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"questionBankId":"qb_demo","mode":"sequential","questionCount":10}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode firstItems = objectMapper.readTree(first.getResponse().getContentAsString())
                .path("data").path("items");
        String firstSessionId = objectMapper.readTree(first.getResponse().getContentAsString())
                .path("data").path("id").asText();
        String firstLastVersion = firstItems.get(1).path("questionVersionId").asText();

        for (int index = 0; index < 2; index++) {
            mockMvc.perform(post("/practice/sessions/" + firstSessionId + "/answers")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"questionVersionId":"%s","answer":["%s"]}
                                    """.formatted(firstItems.get(index).path("questionVersionId").asText(), index == 0 ? "B" : "C")))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(post("/practice/sessions/" + firstSessionId + "/abandon")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        MvcResult second = mockMvc.perform(post("/practice/sessions")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"questionBankId":"qb_demo","mode":"sequential","questionCount":10}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode secondItems = objectMapper.readTree(second.getResponse().getContentAsString())
                .path("data").path("items");
        String secondSessionId = objectMapper.readTree(second.getResponse().getContentAsString())
                .path("data").path("id").asText();
        assertThat(secondItems.get(0).path("questionVersionId").asText()).isNotEqualTo(firstItems.get(0).path("questionVersionId").asText());
        assertThat(secondItems.get(0).path("questionVersionId").asText()).isNotEqualTo(firstLastVersion);

        mockMvc.perform(post("/practice/sessions/" + secondSessionId + "/abandon")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        MvcResult restarted = mockMvc.perform(post("/practice/sessions")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"questionBankId":"qb_demo","mode":"sequential","questionCount":10,"restartRound":true}
                                """))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode restartedItems = objectMapper.readTree(restarted.getResponse().getContentAsString())
                .path("data").path("items");
        assertThat(restartedItems.get(0).path("questionVersionId").asText())
                .isEqualTo(firstItems.get(0).path("questionVersionId").asText());

        mockMvc.perform(post("/practice/sessions/"
                        + objectMapper.readTree(restarted.getResponse().getContentAsString()).path("data").path("id").asText()
                        + "/abandon")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }

    private void abandonActivePractice(String token) throws Exception {
        MvcResult active = mockMvc.perform(get("/practice/sessions/active")
                        .header("Authorization", "Bearer " + token))
                .andReturn();
        JsonNode data = objectMapper.readTree(active.getResponse().getContentAsString()).path("data");
        if (data.hasNonNull("id") && !data.path("id").asText().isBlank()) {
            mockMvc.perform(post("/practice/sessions/" + data.path("id").asText() + "/abandon")
                            .header("Authorization", "Bearer " + token))
                    .andReturn();
        }
    }
}
