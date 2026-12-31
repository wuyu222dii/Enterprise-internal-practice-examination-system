package com.examsystem.modules.importjob;

import com.examsystem.common.JsonHelper;
import com.examsystem.modules.question.entity.QuestionVersion;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;

final class QuestionImportDeduper {

    private QuestionImportDeduper() {
    }

    static void apply(Map<String, Object> preview, List<QuestionVersion> bankVersions) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> validRows = new ArrayList<>(
                (List<Map<String, Object>>) preview.getOrDefault("validRows", List.of()));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> errorRows = new ArrayList<>(
                (List<Map<String, Object>>) preview.getOrDefault("errorRows", List.of()));

        Map<String, Set<String>> bankAnswers = new HashMap<>();
        for (QuestionVersion version : bankVersions) {
            String key = QuestionContentFingerprint.contentKey(version.getType(), version.getStem(),
                    JsonHelper.toMapList(version.getOptionsJson()));
            bankAnswers.computeIfAbsent(key, ignored -> new HashSet<>()).add(
                    QuestionContentFingerprint.answerKey(version.getType(), JsonHelper.toStringList(version.getStandardAnswer())));
        }

        // Decide the whole group before retaining the first row. A later conflicting answer invalidates it too.
        Map<String, Set<String>> fileAnswers = new HashMap<>();
        List<String> keys = new ArrayList<>();
        for (Map<String, Object> row : validRows) {
            String type = String.valueOf(row.get("type"));
            String key = QuestionContentFingerprint.contentKey(type, String.valueOf(row.get("stem")), optionsOf(row));
            keys.add(key);
            fileAnswers.computeIfAbsent(key, ignored -> new HashSet<>()).add(
                    QuestionContentFingerprint.answerKey(type, answersOf(row)));
        }
        List<Map<String, Object>> kept = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < validRows.size(); i++) {
            var row = validRows.get(i);
            String key = keys.get(i);
            Set<String> incoming = fileAnswers.get(key);
            if (incoming.size() > 1) {
                errorRows.add(conflictError(row, "conflict", "文件中同题答案不一致，请统一答案后重新上传"));
            } else if (bankAnswers.containsKey(key)) {
                boolean same = bankAnswers.get(key).equals(incoming);
                errorRows.add(conflictError(row, same ? "duplicate" : "conflict", same
                        ? "与库中已有题目重复，请移除此行" : "与库中已有题目答案冲突，请在单题维护中修订"));
            } else if (!seen.add(key)) {
                errorRows.add(conflictError(row, "duplicate", "与文件内前一条题目重复，请移除此行"));
            } else {
                kept.add(row);
            }
        }
        preview.put("validRows", kept);
        preview.put("errorRows", errorRows);
    }

    static List<String> rowIdentities(List<Map<String, Object>> rows) {
        List<String> ids = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            ids.add(String.valueOf(row.getOrDefault("sheetName", "")) + "#" + row.get("rowNum"));
        }
        return ids;
    }

    private static Map<String, Object> conflictError(Map<String, Object> row, String errorType, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("sheetName", row.get("sheetName"));
        error.put("rowNum", row.get("rowNum"));
        error.put("errorType", errorType);
        error.put("field", "stem");
        error.put("stemSummary", QuestionContentFingerprint.stemSummary(String.valueOf(row.getOrDefault("stem", ""))));
        error.put("message", message);
        return error;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> optionsOf(Map<String, Object> row) {
        return row.get("options") instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
    }

    private static List<String> answersOf(Map<String, Object> row) {
        return row.get("standardAnswer") instanceof List<?> list
                ? list.stream().map(String::valueOf).toList()
                : List.of();
    }
}
