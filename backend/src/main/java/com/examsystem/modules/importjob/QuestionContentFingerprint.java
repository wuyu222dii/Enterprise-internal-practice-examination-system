package com.examsystem.modules.importjob;

import com.examsystem.common.JsonHelper;
import com.examsystem.modules.scoring.ScoringService;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Duplicate/conflict key: bank + normalized type + stem + ordered options.
 * Answer fingerprint is compared separately (same → duplicate, different → conflict).
 */
final class QuestionContentFingerprint {

    private QuestionContentFingerprint() {
    }

    static String contentKey(String type, String stem, List<Map<String, Object>> options) {
        List<String> components = new ArrayList<>(List.of(normalize(type), normalize(stem)));
        for (Map<String, Object> option : options) {
            components.add(normalize(String.valueOf(option.get("key"))));
            components.add(normalize(String.valueOf(option.get("text"))));
        }
        return JsonHelper.toJson(components);
    }

    static String answerKey(String type, List<String> answers) {
        if ("essay".equals(type)) return JsonHelper.toJson(answers.stream()
                .map(ScoringService::normalizeEssay).distinct().sorted().toList());
        return JsonHelper.toJson(answers.stream().map(a -> a.strip().toUpperCase(Locale.ROOT))
                .distinct().sorted().toList());
    }

    static String stemSummary(String stem) {
        String normalized = stem == null ? "" : stem.replace('\u3000', ' ').trim();
        return normalized.length() <= 80 ? normalized : normalized.substring(0, 80);
    }

    static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\r\n", "\n").replace('\r', '\n').strip();
    }
}
