package com.examsystem;

import com.examsystem.modules.exam.repository.ExamAttemptRepository;
import com.examsystem.modules.exam.repository.ExamRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.List;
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
class PublishExamIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ExamRepository exams;

    @Autowired
    private ExamAttemptRepository attempts;

    @Test
    void overlappingRulesFailPreflight() throws Exception {
        String adminToken = TestAuthHelper.loginAdmin(mockMvc, objectMapper);
        MvcResult create = mockMvc.perform(post("/admin/exams")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"重叠规则考试\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String examId = objectMapper.readTree(create.getResponse().getContentAsString())
                .path("data").path("id").asText();

        mockMvc.perform(put("/admin/exams/" + examId + "/wizard/basic")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"重叠规则考试","openStartAt":"%s","stopAttemptAt":"%s"}
                                """.formatted(Instant.now(), Instant.now().plusSeconds(7200))))
                .andExpect(status().isOk());
        mockMvc.perform(put("/admin/exams/" + examId + "/wizard/rules")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "durationMinutes": 60,
                                  "maxAttempts": 1,
                                  "passingScore": 0,
                                  "ruleLines": [
                                    %s,
                                    %s
                                  ]
                                }
                                """.formatted(
                                TestExamHelper.ruleLine("qb_demo", "singleChoice", 1),
                                TestExamHelper.ruleLine("qb_demo", "singleChoice", 1)
                        )))
                .andExpect(status().isOk());
        mockMvc.perform(put("/admin/exams/" + examId + "/wizard/assignees")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"selected\",\"employeeIds\":[\"emp_admin\"]}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/admin/exams/" + examId + "/preflight")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ready").value(false))
                .andExpect(jsonPath("$.data.issues[?(@.code == 'EXM_OVERLAPPING_RULES')]").isNotEmpty());

        mockMvc.perform(post("/admin/exams/" + examId + "/publish")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void publishedExamRejectsRuleEditsAndPaperStaysOnPublishedVersion() throws Exception {
        String adminToken = TestAuthHelper.loginAdmin(mockMvc, objectMapper);
        String examToken = TestAuthHelper.loginAdminForExamClient(mockMvc, objectMapper);
        String examId = TestExamHelper.createAndPublishExam(mockMvc, objectMapper, adminToken, "冻结卷考试",
                List.of(TestExamHelper.ruleLine("qb_demo", "singleChoice", 10)), 3, null);

        mockMvc.perform(put("/admin/exams/" + examId + "/wizard/rules")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ruleLines\":[]}"))
                .andExpect(status().isUnprocessableEntity());

        var revision = post("/questions/q_demo_01/versions")
                    .header("Authorization", "Bearer " + adminToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {
                              "type": "singleChoice",
                              "baseVersionId": "qv_demo_01",
                              "stem": "改题后不应出现在已发布卷",
                              "options": [{"key":"A","text":"1"},{"key":"B","text":"2"}],
                              "standardAnswer": ["B"],
                              "difficulty": "easy"
                            }
                            """);
        mockMvc.perform(revision).andExpect(status().isCreated());
        mockMvc.perform(revision).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("QST_VERSION_CONFLICT"));

        String attemptId = TestExamHelper.startAttempt(mockMvc, objectMapper, examToken, examId);
        mockMvc.perform(get("/attempts/" + attemptId + "/paper")
                        .header("Authorization", "Bearer " + examToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(10))
                .andExpect(jsonPath("$.data.items[?(@.stem == '改题后不应出现在已发布卷')]").isEmpty());
    }

    @Test
    void resultHidesPassConclusionUnlessPolicyAllows() throws Exception {
        String adminToken = TestAuthHelper.loginAdmin(mockMvc, objectMapper);
        String examToken = TestAuthHelper.loginAdminForExamClient(mockMvc, objectMapper);
        String examId = TestExamHelper.createAndPublishExam(
                mockMvc,
                objectMapper,
                adminToken,
                "成绩可见性考试",
                List.of(TestExamHelper.ruleLine("qb_demo", "singleChoice", 2)),
                2,
                """
                        {
                          "summaryVisible": true,
                          "passingScoreVisible": true,
                          "passConclusionVisible": false,
                          "showExplanation": true,
                          "perItemReviewAllowed": true
                        }
                        """
        );
        String attemptId = TestExamHelper.startAttempt(mockMvc, objectMapper, examToken, examId);
        JsonNode items = objectMapper.readTree(mockMvc.perform(get("/attempts/" + attemptId + "/paper")
                        .header("Authorization", "Bearer " + examToken))
                .andReturn().getResponse().getContentAsString()).path("data").path("items");
        for (JsonNode item : items) {
            mockMvc.perform(put("/attempts/" + attemptId + "/answers/" + item.path("itemId").asText())
                            .header("Authorization", "Bearer " + examToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"answer\":[\"B\"],\"answerVersion\":1}"))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(post("/attempts/" + attemptId + "/submit")
                        .header("Authorization", "Bearer " + examToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"manual\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/attempts/" + attemptId + "/result")
                        .header("Authorization", "Bearer " + examToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.passed").doesNotExist())
                .andExpect(jsonPath("$.data.passingScore").doesNotExist())
                .andExpect(jsonPath("$.data.canStartNewAttempt").value(false))
                .andExpect(jsonPath("$.data.items").doesNotExist());

        mockMvc.perform(post("/exams/" + examId + "/attempts")
                        .header("Authorization", "Bearer " + examToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isUnprocessableEntity());

        var exam = exams.findById(examId).orElseThrow();
        exam.setStopAttemptAt(Instant.now().minusSeconds(25));
        exams.save(exam);
        mockMvc.perform(get("/exams/records").header("Authorization", "Bearer " + examToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].attemptId").value(attemptId))
                .andExpect(jsonPath("$.data.items[0].isOfficialAttempt").value(true))
                .andExpect(jsonPath("$.data.items[0].visibility.perItemReviewAllowed").value(true))
                .andExpect(jsonPath("$.data.items[0].items").doesNotExist());
        assertThat(attempts.findById(attemptId).orElseThrow().getReviewDisclosedAt()).isNull();
        mockMvc.perform(get("/attempts/" + attemptId + "/result").header("Authorization", "Bearer " + examToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.visibility.showExplanation").value(true))
                .andExpect(jsonPath("$.data.attempts[0].isOfficialAttempt").value(true))
                .andExpect(jsonPath("$.data.attempts[0].passed").doesNotExist())
                .andExpect(jsonPath("$.data.attempts[0].items").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].earnedScore").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].stem").isNotEmpty())
                .andExpect(jsonPath("$.data.items[0].standardAnswer").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].userAnswer").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].isCorrect").doesNotExist());
        assertThat(attempts.findById(attemptId).orElseThrow().getReviewDisclosedAt()).isNotNull();
    }

    @Test
    void publishFromFixedBankIncludesEveryActiveQuestionInBankOrder() throws Exception {
        String adminToken = TestAuthHelper.loginAdmin(mockMvc, objectMapper);
        String examToken = TestAuthHelper.loginAdminForExamClient(mockMvc, objectMapper);

        MvcResult create = mockMvc.perform(post("/admin/exams")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"整库入卷考试\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String examId = objectMapper.readTree(create.getResponse().getContentAsString())
                .path("data").path("id").asText();

        mockMvc.perform(put("/admin/exams/" + examId + "/wizard/basic")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"整库入卷考试","openStartAt":"%s","stopAttemptAt":"%s"}
                                """.formatted(Instant.now().minusSeconds(60), Instant.now().plusSeconds(7200))))
                .andExpect(status().isOk());

        mockMvc.perform(put("/admin/exams/" + examId + "/wizard/rules")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "paperMode": "fixedBank",
                                  "fixedBankId": "qb_demo",
                                  "scorePerQuestion": 2,
                                  "durationMinutes": 60,
                                  "maxAttempts": 1,
                                  "passingScore": 10
                                }
                                """))
                .andExpect(status().isOk());

        mockMvc.perform(put("/admin/exams/" + examId + "/wizard/assignees")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"mode":"selected","employeeIds":["emp_admin"]}
                                """))
                .andExpect(status().isOk());

        mockMvc.perform(post("/admin/exams/" + examId + "/preflight")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ready").value(true));

        mockMvc.perform(post("/admin/exams/" + examId + "/publish")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());

        String attemptId = TestExamHelper.startAttempt(mockMvc, objectMapper, examToken, examId);
        JsonNode banks = objectMapper.readTree(mockMvc.perform(get("/question-banks")
                        .header("Authorization", "Bearer " + adminToken))
                .andReturn().getResponse().getContentAsString()).path("data");
        int activeCount = 10;
        for (JsonNode bank : banks) {
            if ("qb_demo".equals(bank.path("id").asText())) {
                activeCount = bank.path("activeQuestionCount").asInt(10);
            }
        }
        MvcResult paper = mockMvc.perform(get("/attempts/" + attemptId + "/paper")
                        .header("Authorization", "Bearer " + examToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(activeCount))
                .andReturn();
        JsonNode items = objectMapper.readTree(paper.getResponse().getContentAsString())
                .path("data").path("items");
        assertThat(items).hasSize(activeCount);
        java.util.Set<String> stems = new java.util.HashSet<>();
        items.forEach(item -> stems.add(item.path("stem").asText()));
        assertThat(stems).anyMatch(stem -> stem.contains("演示题 1"));
        assertThat(stems).anyMatch(stem -> stem.contains("演示题 10"));
        assertThat(items.get(0).path("score").asDouble()).isEqualTo(2.0);
    }

    @Test
    void associatedMakeupRequiresConfirmationForDisclosedPaperAndCountsEachEmployeeOnce() throws Exception {
        String admin = TestAuthHelper.loginAdmin(mockMvc, objectMapper);
        String employee = TestAuthHelper.loginAdminForExamClient(mockMvc, objectMapper);
        String token = "Bearer " + admin;
        String root = TestExamHelper.createAndPublishExam(mockMvc, objectMapper, admin, "关联考试",
                List.of(TestExamHelper.ruleLine("qb_demo", "singleChoice", 2)), 1, "{\"showExplanation\":true}");
        String path = "/admin/exams/" + root;
        String attempt = TestExamHelper.startAttempt(mockMvc, objectMapper, employee, root);
        var delayed = attempts.findById(attempt).orElseThrow();
        delayed.setExpiresAt(Instant.now().minusSeconds(61));
        attempts.save(delayed);
        mockMvc.perform(get(path + "/monitor").header("Authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.attentionAttempts[0].attemptId").value(attempt));
        submitAndClose(employee, attempt, root);
        assertThat(attempts.findById(attempt).orElseThrow().isAttentionFlag()).isFalse();
        mockMvc.perform(get("/attempts/" + attempt + "/result").header("Authorization", "Bearer " + employee))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(2));
        mockMvc.perform(get(path + "/analysis").header("Authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.questions[0].unanswered").value(1));
        mockMvc.perform(post(path + "/attempts/" + attempt + "/void").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employeeVisibleReason\":\"请参加新场次\",\"internalReason\":\"测试作废\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(get(path + "/coverage").header("Authorization", token))
                .andExpect(jsonPath("$.data.employees[0].status").value("无有效成绩"));
        mockMvc.perform(get("/exams/" + root).header("Authorization", "Bearer " + employee))
                .andExpect(jsonPath("$.data.reviewAvailable").value(false))
                .andExpect(jsonPath("$.data.participationStatus").value("已参加无有效交卷"));
        String copy = mockMvc.perform(post(path + "/copy").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"makeup\":true,\"employeeIds\":[\"emp_admin\"]}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String makeup = objectMapper.readTree(copy).path("data").path("id").asText();
        String draft = "/admin/exams/" + makeup;
        mockMvc.perform(put(draft + "/wizard/basic").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"openStartAt":"%s","stopAttemptAt":"%s"}
                                """.formatted(Instant.now().minusSeconds(60), Instant.now().plusSeconds(7200))))
                .andExpect(status().isOk());
        mockMvc.perform(post(draft + "/preflight").header("Authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.reusedQuestions.length()").value(2));
        var consent = objectMapper.createObjectNode().put("reuseConfirmed", true).put("reuseReason", "获准复用");
        var preview = mockMvc.perform(post(draft + "/preflight").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content(consent.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.ready").value(true))
                .andReturn().getResponse().getContentAsString();
        mockMvc.perform(post(draft + "/publish").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content(consent.put("previewToken", "stale").toString()))
                .andExpect(status().isConflict());
        consent.put("previewToken", objectMapper.readTree(preview).path("data").path("previewToken").asText());
        mockMvc.perform(post(draft + "/publish").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content(consent.toString()))
                .andExpect(status().isOk());
        submitAndClose(employee, TestExamHelper.startAttempt(mockMvc, objectMapper, employee, makeup), makeup);
        mockMvc.perform(get("/exams/" + makeup).header("Authorization", "Bearer " + employee))
                .andExpect(jsonPath("$.data.isMakeup").value(true))
                .andExpect(jsonPath("$.data.makeupOf").doesNotExist())
                .andExpect(jsonPath("$.data.reviewAvailable").value(true));
        mockMvc.perform(get(path + "/coverage").header("Authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.rounds.length()").value(2))
                .andExpect(jsonPath("$.data.assignedCount").value(1)).andExpect(jsonPath("$.data.passedCount").value(1));
        mockMvc.perform(get(path + "/monitor").header("Authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.attentionAttempts").isEmpty());
    }

    private void submitAndClose(String token, String attempt, String examId) throws Exception {
        mockMvc.perform(post("/attempts/" + attempt + "/submit").header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isOk());
        var exam = exams.findById(examId).orElseThrow();
        exam.setStopAttemptAt(Instant.now().minusSeconds(25));
        exams.save(exam);
    }
}
