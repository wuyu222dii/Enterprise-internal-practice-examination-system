package com.examsystem.modules.exam;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * VIS-01 / AD-11 result disclosure flags derived from published {@code resultPolicy}.
 */
final class ExamResultVisibility {

    private ExamResultVisibility() {
    }

    static Map<String, Object> flags(
            Map<String, Object> resultPolicy,
            boolean submittedAndAvailable,
            String lifecycle
    ) {
        Map<String, Object> policy = resultPolicy == null ? Map.of() : resultPolicy;
        String revealTiming = stringVal(policy.get("revealTiming"), "afterSubmit");
        boolean timingOk = "afterSubmit".equals(revealTiming) || "ended".equals(lifecycle);
        boolean summaryVisible = submittedAndAvailable && timingOk && boolVal(policy.get("summaryVisible"), true);
        boolean passVisible = summaryVisible && firstBool(policy, "showPassConclusion", "passConclusionVisible");
        boolean review = summaryVisible && "ended".equals(lifecycle);
        boolean explanation = review && boolVal(policy.get("showExplanation"), false);
        // Only legacy policies had a single answer flag. In newer ones it also covers explanation-only review.
        boolean answers = review && boolVal(policy.get("showAnswers"),
                !policy.containsKey("showExplanation") && boolVal(policy.get("perItemReviewAllowed"), false));
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("summaryVisible", summaryVisible);
        map.put("revealTiming", revealTiming);
        map.put("showScore", summaryVisible && boolVal(policy.get("showScore"), true));
        map.put("passingScoreVisible", passVisible && boolVal(policy.get("passingScoreVisible"), false));
        map.put("passConclusionVisible", passVisible);
        map.put("showCorrectCount", summaryVisible && boolVal(policy.get("showCorrectCount"), false));
        map.put("showWrongCount", summaryVisible && boolVal(policy.get("showWrongCount"), false));
        map.put("perItemReviewAllowed", answers || explanation);
        map.put("showAnswers", answers);
        map.put("showExplanation", explanation);
        return map;
    }

    static boolean flag(Map<String, Object> visibility, String key) {
        return Boolean.TRUE.equals(visibility.get(key));
    }

    private static boolean firstBool(Map<String, Object> policy, String primary, String alias) {
        if (policy.containsKey(primary)) {
            return boolVal(policy.get(primary), false);
        }
        return boolVal(policy.get(alias), false);
    }

    private static boolean boolVal(Object value, boolean defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    private static String stringVal(Object value, String defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() || "null".equals(text) ? defaultValue : text;
    }
}
