package com.examsystem.modules.scoring;

import com.examsystem.common.JsonHelper;
import com.examsystem.modules.question.entity.QuestionVersion;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

@Service
public class ScoringService {

    private static final Pattern WHITESPACE = Pattern.compile("(?U)\\s+");

    public boolean isCorrect(QuestionVersion version, List<String> userAnswer) {
        List<String> standard = JsonHelper.toStringList(version.getStandardAnswer());
        // Historical essay imports with multiple values were never graded as alternatives.
        if ("essay".equals(version.getType()) && !version.isEssayAlternatives() && standard.size() != 1) {
            return false;
        }
        return matches(version.getType(), standard, userAnswer);
    }

    public boolean isCorrect(String questionType, String standardAnswerJson, List<String> userAnswer) {
        return matches(questionType, JsonHelper.toStringList(standardAnswerJson), userAnswer);
    }

    private boolean matches(String questionType, List<String> standard, List<String> userAnswer) {
        if (userAnswer == null || userAnswer.isEmpty()) {
            return false;
        }
        if ("essay".equals(questionType)) {
            String text = userAnswer.size() == 1 ? normalizeEssay(userAnswer.get(0)) : "";
            return !text.isEmpty() && standard.stream().map(ScoringService::normalizeEssay).anyMatch(text::equals);
        }
        List<String> selected = userAnswer.stream().filter(Objects::nonNull).map(String::trim)
                .filter(value -> !value.isEmpty()).toList();
        return switch (questionType) {
            case "singleChoice", "trueFalse" -> selected.size() == 1 && standard.equals(selected);
            case "multipleChoice" -> !selected.isEmpty() && new HashSet<>(standard).equals(new HashSet<>(selected));
            default -> false;
        };
    }

    public static String normalizeEssay(String text) {
        return text == null ? "" : WHITESPACE.matcher(text).replaceAll(" ").trim();
    }
}
