package com.examsystem.modules.importjob;

import com.examsystem.common.JsonHelper;
import com.examsystem.modules.question.QuestionText;
import org.apache.poi.ss.usermodel.Row;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.examsystem.modules.importjob.QuestionWorkbookReader.cellValue;

final class QuestionRowParser {

    private static final Set<String> VALID_TYPES = Set.of("singleChoice", "multipleChoice", "trueFalse", "essay");
    private static final Set<String> VALID_DIFFICULTIES = Set.of("easy", "medium", "hard");

    private QuestionRowParser() {
    }

    static ParsedRow parse(Row row, Map<String, Integer> cols, Format format) {
        ParsedRow parsed = switch (format) {
            case LEGACY_BANK -> parseLegacyRow(row, cols);
            case STANDARD -> parseStandardRow(row, cols);
            case JSON_COLUMNS -> parseJsonRow(row, cols);
            case UNKNOWN -> ParsedRow.fail(List.of("无法识别的表头"));
        };
        return parsed.errors.isEmpty() ? validateText(parsed) : parsed;
    }

    static String stem(Row row, Map<String, Integer> cols) {
        return firstNonBlank(col(row, cols, "题干"), col(row, cols, "stem"), col(row, cols, "题目内容"));
    }

    private static ParsedRow validateText(ParsedRow parsed) {
        List<String> errors = new ArrayList<>();
        if (parsed.categoryName != null && parsed.categoryName.length() > 200) {
            errors.add("分类名称最多 200 个字符");
        }
        if (parsed.knowledgePointName != null && parsed.knowledgePointName.length() > 200) {
            errors.add("知识点名称最多 200 个字符");
        }
        if (!QuestionText.isPlain(parsed.stem)) {
            errors.add("题干仅允许纯文本与换行");
        }
        if (!QuestionText.isPlain(parsed.explanation)) {
            errors.add("解析仅允许纯文本与换行");
        }
        if (parsed.standardAnswer.stream().anyMatch(a -> a == null || a.isBlank() || !QuestionText.isPlain(a))) {
            errors.add("正确答案仅允许纯文本与换行");
        }
        if (parsed.options.stream().anyMatch(o -> !(o.get("text") instanceof String s)
                || s.isBlank() || !QuestionText.isPlain(s) || !Set.of("key", "text").containsAll(o.keySet()))) {
            errors.add("选项必须是非空纯文本，可换行");
        }
        return errors.isEmpty() ? parsed : ParsedRow.fail(errors);
    }

    private static ParsedRow parseLegacyRow(Row row, Map<String, Integer> cols) {
        List<String> errors = new ArrayList<>();
        String level1 = col(row, cols, "一级科目");
        String level2 = col(row, cols, "二级科目");
        String level3 = col(row, cols, "三级科目");
        String typeLabel = col(row, cols, "题型");
        String difficultyLabel = firstNonBlank(col(row, cols, "难易度"), col(row, cols, "难度"));
        String content = col(row, cols, "题目内容");
        String answerRaw = col(row, cols, "正确答案");
        String examKind = col(row, cols, "试题类型");

        String type = mapType(typeLabel);
        if (type == null) {
            errors.add("题型无效，应为 判断 / 单选 / 多选 / 解答题");
        }
        String difficulty = mapDifficulty(difficultyLabel);
        if (difficulty == null) {
            errors.add("难易度无效，应为 易/中/难 或 简单/一般/困难");
        }
        String categoryName = resolveCategory(level1, level2, level3);
        String knowledgePointName = resolveKnowledgePoint(level1, level2, level3);
        if (categoryName == null) {
            errors.add("一级/二级/三级科目至少填写一项作为分类");
        }
        if (content.isBlank()) {
            errors.add("题目内容不能为空");
        }
        if (answerRaw.isBlank()) {
            errors.add("正确答案不能为空");
        }
        if (!errors.isEmpty()) {
            return ParsedRow.fail(errors);
        }

        String stem;
        List<Map<String, Object>> options;
        if ("trueFalse".equals(type) || "essay".equals(type)) {
            stem = content.trim();
            options = "trueFalse".equals(type) ? QuestionOptions.trueFalseOptions() : List.of();
        } else {
            QuestionOptions.SplitContent split = QuestionOptions.splitStemAndOptions(content);
            stem = split.stem();
            options = split.options();
            if (stem.isBlank()) {
                errors.add("未能从题目内容中解析题干，请将题干与选项换行");
            }
            if (options.size() < 2) {
                errors.add("未能从题目内容中解析选项，请用 Alt+Enter 换行并按 A．B．C．D 格式填写");
            } else {
                String seqError = QuestionOptions.sequentialKeysError(options);
                if (seqError != null) {
                    errors.add(seqError);
                }
            }
        }

        List<String> standardAnswer = QuestionOptions.parseAnswer(type, answerRaw, options, errors);
        if (!errors.isEmpty()) {
            return ParsedRow.fail(errors);
        }
        String explanation = examKind.isBlank() ? null : "试题类型：" + examKind;
        return ParsedRow.ok(type, stem, options, standardAnswer, difficulty, categoryName, knowledgePointName,
                explanation, null);
    }

    private static ParsedRow parseStandardRow(Row row, Map<String, Integer> cols) {
        List<String> errors = new ArrayList<>();
        String categoryName = col(row, cols, "分类");
        String knowledgePointName = blankToNull(col(row, cols, "知识点"));
        String type = mapType(col(row, cols, "题型"));
        String stem = col(row, cols, "题干");
        String answerRaw = col(row, cols, "正确答案");
        String explanation = blankToNull(col(row, cols, "解析"));
        String difficulty = mapDifficulty(firstNonBlank(col(row, cols, "难度"), "中等"));
        String scoreRaw = col(row, cols, "分值");

        if (categoryName.isBlank()) {
            errors.add("分类不能为空");
        }
        if (type == null) {
            errors.add("题型无效，应为 单选 / 多选 / 判断 / 解答题");
        }
        if (stem.isBlank()) {
            errors.add("题干不能为空");
        }
        if (answerRaw.isBlank()) {
            errors.add("正确答案不能为空");
        }
        if (difficulty == null) {
            errors.add("难度无效，应为 简单 / 中等 / 困难");
        }

        List<Map<String, Object>> options = standardOptions(row, cols, type, errors);
        if ("trueFalse".equals(type) && !Set.of("正确", "错误").contains(answerRaw)) {
            errors.add("判断题答案只能填写正确或错误");
        }
        BigDecimal score = parseScore(scoreRaw, errors);
        if (!errors.isEmpty()) {
            return ParsedRow.fail(errors);
        }
        List<String> standardAnswer = new ArrayList<>(QuestionOptions.parseAnswer(type, answerRaw, options, errors));
        String alternatives = col(row, cols, "等价答案");
        if (!alternatives.isBlank()) {
            if (!"essay".equals(type)) {
                errors.add("仅解答题可以填写等价答案");
            }
            alternatives.lines().map(String::strip).filter(s -> !s.isEmpty()).forEach(standardAnswer::add);
        }
        if (!errors.isEmpty()) {
            return ParsedRow.fail(errors);
        }
        return ParsedRow.ok(type, stem.trim(), options, standardAnswer, difficulty, categoryName.trim(),
                knowledgePointName, explanation, score);
    }

    private static List<Map<String, Object>> standardOptions(
            Row row, Map<String, Integer> cols, String type, List<String> errors
    ) {
        List<Map<String, Object>> options = new ArrayList<>();
        if ("trueFalse".equals(type)) {
            for (String key : List.of("A", "B", "C", "D", "E", "F")) {
                if (!col(row, cols, "选项" + key).isBlank()) {
                    errors.add("判断题的选项 A–D 必须为空");
                    break;
                }
            }
            options = QuestionOptions.trueFalseOptions();
        } else if ("essay".equals(type)) {
            if (List.of("A", "B", "C", "D").stream().anyMatch(k -> !col(row, cols, "选项" + k).isEmpty())) {
                errors.add("解答题的选项 A–D 必须为空");
            }
            options = List.of();
        } else if (type != null) {
            boolean seenBlank = false;
            for (String key : List.of("A", "B", "C", "D", "E", "F")) {
                String text = col(row, cols, "选项" + key);
                if (text.isBlank()) {
                    seenBlank = true;
                    continue;
                }
                if (seenBlank) {
                    errors.add("选项不得从中间断档");
                    break;
                }
                options.add(QuestionOptions.option(key, text));
            }
            if (options.size() < 2) {
                errors.add("单选、多选至少需要选项 A、B");
            }
        }
        return options;
    }

    private static ParsedRow parseJsonRow(Row row, Map<String, Integer> cols) {
        List<String> errors = new ArrayList<>();
        String type = col(row, cols, "type").trim();
        String stem = col(row, cols, "stem");
        String optionsRaw = col(row, cols, "options");
        String standardAnswerRaw = col(row, cols, "standardAnswer");
        String difficultyRaw = col(row, cols, "difficulty").trim();

        if (type.isBlank()) {
            errors.add("type 不能为空");
        } else if (!VALID_TYPES.contains(type)) {
            errors.add("type 无效，应为 singleChoice/multipleChoice/trueFalse/essay");
        }
        if (stem.isBlank()) {
            errors.add("stem 不能为空");
        }
        boolean essay = "essay".equals(type);
        List<Map<String, Object>> options = List.of();
        if (optionsRaw.isBlank()) {
            if (!essay) {
                errors.add("options 不能为空");
            }
        } else {
            try {
                Object parsed = JsonHelper.parse(optionsRaw.trim());
                if (!(parsed instanceof List<?> list) || (!essay && list.isEmpty())) {
                    errors.add(essay ? "options 必须为 JSON 数组" : "options 必须为非空 JSON 数组");
                } else {
                    options = castOptionList(list);
                }
            } catch (RuntimeException e) {
                errors.add("options 不是合法 JSON 数组");
            }
        }
        List<String> standardAnswer = List.of();
        if (standardAnswerRaw.isBlank()) {
            errors.add("standardAnswer 不能为空");
        } else {
            try {
                Object parsed = JsonHelper.parse(standardAnswerRaw.trim());
                if (!(parsed instanceof List<?> list) || list.isEmpty()) {
                    errors.add("standardAnswer 必须为非空 JSON 数组");
                } else {
                    if (list.stream().anyMatch(v -> !(v instanceof String))) {
                        errors.add("标准答案必须是文本");
                    } else {
                        standardAnswer = list.stream().map(String::valueOf).toList();
                    }
                }
            } catch (RuntimeException e) {
                errors.add("standardAnswer 不是合法 JSON 数组");
            }
        }
        String difficulty = difficultyRaw.isBlank() ? "medium" : difficultyRaw;
        if (!VALID_DIFFICULTIES.contains(difficulty)) {
            errors.add("difficulty 无效，应为 easy/medium/hard");
        }
        if (!errors.isEmpty()) {
            return ParsedRow.fail(errors);
        }
        return ParsedRow.ok(type, stem.trim(), options, standardAnswer, difficulty, null, null, null, null);
    }

    private static String mapType(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.replace(" ", "").trim();
        return switch (value) {
            case "单选", "singleChoice" -> "singleChoice";
            case "多选", "multipleChoice" -> "multipleChoice";
            case "判断", "trueFalse" -> "trueFalse";
            case "解答题", "简答", "essay" -> "essay";
            default -> VALID_TYPES.contains(value) ? value : null;
        };
    }

    private static String mapDifficulty(String raw) {
        if (raw == null || raw.isBlank()) {
            return "medium";
        }
        String value = raw.replace(" ", "").replace("\u3000", "").trim();
        return switch (value) {
            case "易", "简单", "easy" -> "easy";
            case "中", "一般", "中等", "medium" -> "medium";
            case "难", "困难", "hard" -> "hard";
            default -> VALID_DIFFICULTIES.contains(value) ? value : null;
        };
    }

    private static String resolveCategory(String level1, String level2, String level3) {
        if (!level1.isBlank()) {
            return level1.trim();
        }
        if (!level2.isBlank()) {
            return level2.trim();
        }
        if (!level3.isBlank()) {
            return level3.trim();
        }
        return null;
    }

    private static String resolveKnowledgePoint(String level1, String level2, String level3) {
        if (!level1.isBlank()) {
            if (!level2.isBlank() && !level3.isBlank()) {
                return level2.trim() + "/" + level3.trim();
            }
            if (!level2.isBlank()) {
                return level2.trim();
            }
            if (!level3.isBlank()) {
                return level3.trim();
            }
            return null;
        }
        if (!level2.isBlank() && !level3.isBlank()) {
            return level3.trim();
        }
        return null;
    }

    static boolean isInstructionRow(Row row, Map<String, Integer> cols) {
        String typeCell = col(row, cols, "题型");
        if (mapType(typeCell) != null) {
            return false;
        }
        String joined = new StringBuilder()
                .append(typeCell)
                .append(col(row, cols, "一级科目"))
                .append(col(row, cols, "题目内容"))
                .append(col(row, cols, "题干"))
                .toString();
        return joined.contains("必填") || joined.contains("只能填写") || joined.contains("Alt+Enter")
                || joined.contains("不能跨级");
    }

    static boolean isEmptyRow(Row row, Map<String, Integer> cols) {
        for (int index : cols.values()) {
            if (!cellValue(row, index).isBlank()) {
                return false;
            }
        }
        return true;
    }

    private static String col(Row row, Map<String, Integer> cols, String name) {
        Integer index = cols.get(name);
        if (index == null) {
            return "";
        }
        return cellValue(row, index);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static BigDecimal parseScore(String raw, List<String> errors) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            BigDecimal score = new BigDecimal(raw.trim());
            if (score.compareTo(BigDecimal.ZERO) <= 0 || score.scale() > 2 || score.compareTo(BigDecimal.valueOf(100000000)) >= 0) {
                errors.add("分值必须大于 0，最多 8 位整数和 2 位小数");
                return null;
            }
            return score;
        } catch (NumberFormatException e) {
            errors.add("分值不是合法数字");
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> castOptionList(List<?> list) {
        List<Map<String, Object>> options = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                options.add((Map<String, Object>) map);
            }
        }
        return options;
    }

    enum Format {
        LEGACY_BANK, STANDARD, JSON_COLUMNS, UNKNOWN
    }

    record ParsedRow(
            String type,
            String stem,
            List<Map<String, Object>> options,
            List<String> standardAnswer,
            String difficulty,
            String categoryName,
            String knowledgePointName,
            String explanation,
            BigDecimal defaultScore,
            List<String> errors
    ) {
        static ParsedRow fail(List<String> errors) {
            return new ParsedRow(null, null, List.of(), List.of(), null, null, null, null, null, errors);
        }

        static ParsedRow ok(
                String type,
                String stem,
                List<Map<String, Object>> options,
                List<String> standardAnswer,
                String difficulty,
                String categoryName,
                String knowledgePointName,
                String explanation,
                BigDecimal defaultScore
        ) {
            return new ParsedRow(type, stem, options, standardAnswer, difficulty, categoryName, knowledgePointName,
                    explanation, defaultScore, List.of());
        }
    }
}
