package com.examsystem.modules.scoring;

import com.examsystem.common.JsonHelper;
import com.examsystem.modules.question.entity.QuestionVersion;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Service
public class ScoringService {

    public boolean isCorrect(QuestionVersion version, List<String> userAnswer) {
        // Older JSON imports could store several answers even though the old grader required exactly one.
        if ("essay".equals(version.getType()) && !version.isEssayAlternatives()
                && JsonHelper.toStringList(version.getStandardAnswer()).size() != 1) return false;
        return isCorrect(version.getType(), version.getStandardAnswer(), userAnswer);
    }

    public boolean isCorrect(String questionType, String standardAnswerJson, List<String> userAnswer) {
        List<String> standard = JsonHelper.toStringList(standardAnswerJson);
        List<String> normalizedUser = userAnswer == null ? List.of() : userAnswer.stream()
                .filter(java.util.Objects::nonNull).map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();

        return switch (questionType) {
            case "singleChoice", "trueFalse" -> normalizedUser.size() == 1
                    && standard.size() == 1
                    && standard.get(0).equals(normalizedUser.get(0));
            case "multipleChoice" -> !normalizedUser.isEmpty() && new java.util.HashSet<>(standard).equals(new java.util.HashSet<>(normalizedUser));
            case "essay" -> userAnswer != null && userAnswer.size() == 1 && normalizedUser.size() == 1
                    && !normalizeEssay(normalizedUser.get(0)).isEmpty()
                    && standard.stream().map(ScoringService::normalizeEssay)
                            .anyMatch(normalizeEssay(normalizedUser.get(0))::equals);
            default -> false;
        };
    }

    public static String normalizeEssay(String text) {
        return text == null ? "" : text.replaceAll("(?U)\\s+", " ").trim();
    }

    public List<String> normalizeAnswer(List<String> answer) {
        if (answer == null) {
            return Collections.emptyList();
        }
        return new ArrayList<>(answer);
    }
}
