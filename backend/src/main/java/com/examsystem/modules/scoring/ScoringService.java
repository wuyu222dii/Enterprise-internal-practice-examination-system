package com.examsystem.modules.scoring;

import com.examsystem.common.JsonHelper;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Service
public class ScoringService {

    public boolean isCorrect(String questionType, String standardAnswerJson, List<String> userAnswer) {
        List<String> standard = JsonHelper.toStringList(standardAnswerJson);
        List<String> normalizedUser = userAnswer == null ? List.of() : userAnswer.stream()
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();

        return switch (questionType) {
            case "singleChoice", "trueFalse" -> normalizedUser.size() == 1
                    && standard.size() == 1
                    && standard.get(0).equals(normalizedUser.get(0));
            case "multipleChoice" -> !normalizedUser.isEmpty() && new java.util.HashSet<>(standard).equals(new java.util.HashSet<>(normalizedUser));
            case "essay" -> normalizedUser.size() == 1
                    && standard.size() == 1
                    && normalizeEssay(standard.get(0)).equals(normalizeEssay(normalizedUser.get(0)));
            default -> false;
        };
    }

    private static String normalizeEssay(String text) {
        return text == null ? "" : text.replaceAll("(?U)\\s+", " ").trim();
    }

    public List<String> normalizeAnswer(List<String> answer) {
        if (answer == null) {
            return Collections.emptyList();
        }
        return new ArrayList<>(answer);
    }
}
