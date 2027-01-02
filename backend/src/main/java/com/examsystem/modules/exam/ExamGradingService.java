package com.examsystem.modules.exam;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.IdGenerator;
import com.examsystem.common.JsonHelper;
import com.examsystem.modules.exam.entity.ExamAnswer;
import com.examsystem.modules.exam.entity.ExamAttempt;
import com.examsystem.modules.exam.entity.ExamPaperItem;
import com.examsystem.modules.exam.entity.ExamResult;
import com.examsystem.modules.exam.repository.ExamAnswerRepository;
import com.examsystem.modules.exam.repository.ExamPaperItemRepository;
import com.examsystem.modules.exam.repository.ExamResultRepository;
import com.examsystem.modules.question.QuestionService;
import com.examsystem.modules.question.entity.QuestionVersion;
import com.examsystem.modules.scoring.ScoringService;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class ExamGradingService {

    private final ExamAttentionService attention;
    private final ExamScores examScores;
    private final ExamPaperItemRepository paperItemRepository;
    private final ExamAnswerRepository answerRepository;
    private final ExamResultRepository resultRepository;
    private final QuestionService questionService;
    private final ScoringService scoringService;
    private final ExamAccess access;

    public ExamGradingService(
            ExamAttentionService attention,
            ExamScores examScores,
            ExamPaperItemRepository paperItemRepository,
            ExamAnswerRepository answerRepository,
            ExamResultRepository resultRepository,
            QuestionService questionService,
            ScoringService scoringService,
            ExamAccess access
    ) {
        this.attention = attention;
        this.examScores = examScores;
        this.paperItemRepository = paperItemRepository;
        this.answerRepository = answerRepository;
        this.resultRepository = resultRepository;
        this.questionService = questionService;
        this.scoringService = scoringService;
        this.access = access;
    }

    void scoreAttempt(ExamAttempt attempt) {
        List<ExamPaperItem> items = paperItemRepository.findByExamAttemptIdOrderByItemOrderAsc(attempt.getId());
        if (!attention.completePaper(attempt, items.size())) {
            throw BusinessException.of(ErrorCode.EXM_SNAPSHOT_MISSING, "试卷明细不完整，暂时无法评分", 409);
        }
        // Scoring runs for every expiring attempt at once (PERF-03), so both the versions and the
        // answers are fetched in one query each rather than per paper item.
        Map<String, QuestionVersion> versions = questionService.requireVersions(items.stream()
                .map(ExamPaperItem::getQuestionVersionId)
                .collect(Collectors.toCollection(LinkedHashSet::new)));
        Map<String, ExamAnswer> answersByItem = answerRepository.findByExamAttemptId(attempt.getId()).stream()
                .filter(answer -> ExamAnswer.SAVED.equals(answer.getSaveStatus()))
                .collect(Collectors.toMap(ExamAnswer::getPaperItemId, answer -> answer));

        BigDecimal total = BigDecimal.ZERO;
        BigDecimal max = BigDecimal.ZERO;
        List<Map<String, Object>> details = new ArrayList<>();

        for (ExamPaperItem item : items) {
            max = max.add(item.getScore());
            QuestionVersion version = versions.get(item.getQuestionVersionId());
            ExamAnswer answer = answersByItem.get(item.getId());
            List<String> userAnswer = answer == null ? List.of() : JsonHelper.toStringList(answer.getAnswerJson());
            boolean correct = !userAnswer.isEmpty() && scoringService.isCorrect(version, userAnswer);
            if (correct) {
                total = total.add(item.getScore());
            }
            details.add(Map.of(
                    "itemId", item.getId(),
                    "isCorrect", correct,
                    "score", correct ? item.getScore() : BigDecimal.ZERO,
                    "questionVersionId", version.getId(),
                    "answerVersion", answer == null ? 0 : answer.getAnswerVersion(),
                    "userAnswer", userAnswer,
                    "standardAnswer", JsonHelper.toStringList(version.getStandardAnswer()),
                    "explanation", version.getExplanation() != null ? version.getExplanation() : ""
            ));
        }

        ExamResult result = resultRepository.findByExamAttemptId(attempt.getId()).orElseGet(ExamResult::new);
        if (result.getId() == null) {
            result.setId(IdGenerator.newId("ers"));
            result.setExamAttemptId(attempt.getId());
        }
        result.setTotalScore(total);
        result.setPassed(ExamScores.passed(result, examScores.passingScore(access.getExam(attempt.getExamId()))));
        result.setMaxScore(max);
        result.setDetailJson(JsonHelper.toJson(details));
        result.setOfficialValid(!attempt.isVoided());
        resultRepository.save(result);
    }
}
