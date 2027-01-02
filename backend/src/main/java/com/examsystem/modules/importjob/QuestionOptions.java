package com.examsystem.modules.importjob;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class QuestionOptions {

    private static final Pattern LINE_OPTION = Pattern.compile(
            "^([A-F])(?:[．.、]\\s*|[ \\t]+)(.+)$"
    );
    private static final Pattern LINE_OPTION_NOSEP = Pattern.compile(
            "^([A-F])(?![．.、\\s])(.+)$"
    );
    private static final Pattern INLINE_OPTION = Pattern.compile(
            "(?<![A-Za-z0-9])([A-F])[．.、]\\s*"
    );
    private static final Pattern CHOICE_LETTERS = Pattern.compile("^[A-F]+$");

    private QuestionOptions() {
    }

    static SplitContent splitStemAndOptions(String content) {
        String normalized = content.replace("\r\n", "\n").replace('\r', '\n');
        SplitContent fromLines = splitByLines(normalized);
        SplitContent fromInline = splitInlineOptions(normalized, true);
        return preferRicherSplit(fromLines, fromInline);
    }

    private static SplitContent splitByLines(String normalized) {
        String[] lines = normalized.split("\n", -1);
        int firstOptionLine = -1;
        List<Map<String, Object>> lineOptions = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            List<Map<String, Object>> onLine = optionsOnLine(line);
            if (!onLine.isEmpty()) {
                if (firstOptionLine < 0) {
                    firstOptionLine = i;
                }
                lineOptions.addAll(onLine);
            } else if (firstOptionLine >= 0 && !lineOptions.isEmpty()) {
                Map<String, Object> last = lineOptions.get(lineOptions.size() - 1);
                last.put("text", last.get("text") + " " + line);
            }
        }
        if (firstOptionLine > 0 && lineOptions.size() >= 2) {
            String stem = String.join("\n", Arrays.copyOfRange(lines, 0, firstOptionLine)).trim();
            return new SplitContent(stem, lineOptions);
        }
        return new SplitContent(normalized.trim(), List.of());
    }

    private static List<Map<String, Object>> optionsOnLine(String line) {
        List<Map<String, Object>> inline = splitInlineOptions(line, false).options();
        if (inline.size() >= 2) {
            return inline;
        }
        Matcher labeled = LINE_OPTION.matcher(line);
        if (labeled.matches()) {
            return List.of(option(labeled.group(1), labeled.group(2).trim()));
        }
        Matcher nosep = LINE_OPTION_NOSEP.matcher(line);
        if (nosep.matches()) {
            return List.of(option(nosep.group(1), nosep.group(2).trim()));
        }
        return List.of();
    }

    private static SplitContent preferRicherSplit(SplitContent fromLines, SplitContent fromInline) {
        int lineScore = optionSplitScore(fromLines);
        int inlineScore = optionSplitScore(fromInline);
        if (inlineScore > lineScore) {
            return fromInline;
        }
        if (lineScore > 0) {
            return fromLines;
        }
        return fromInline.options().size() >= 2 ? fromInline : fromLines;
    }

    private static int optionSplitScore(SplitContent split) {
        if (split.options().size() < 2) {
            return 0;
        }
        Object first = split.options().get(0).get("key");
        return "A".equals(String.valueOf(first)) ? split.options().size() : 0;
    }

    private static SplitContent splitInlineOptions(String content, boolean includesStem) {
        String searchable = includesStem ? content.replace('\u3000', ' ') : content;
        List<MatchResult> marks = INLINE_OPTION.matcher(searchable).results().toList();
        // A line can continue with B or C. A whole question must begin with option A.
        if (marks.size() < 2 || (includesStem && !"A".equals(marks.get(0).group(1)))) {
            return new SplitContent(content.trim(), List.of());
        }
        String stem = searchable.substring(0, marks.get(0).start()).trim();
        List<Map<String, Object>> options = new ArrayList<>(marks.size());
        for (int i = 0; i < marks.size(); i++) {
            MatchResult mark = marks.get(i);
            int end = i + 1 < marks.size() ? marks.get(i + 1).start() : searchable.length();
            String text = searchable.substring(mark.end(), end).trim();
            if (!text.isEmpty()) {
                options.add(option(mark.group(1), text));
            }
        }
        return new SplitContent(stem, options);
    }

    static List<String> parseAnswer(String type, String raw, List<Map<String, Object>> options, List<String> errors) {
        String trimmed = raw == null ? "" : raw.trim();
        if ("trueFalse".equals(type)) {
            String mapped = mapTrueFalseAnswer(trimmed);
            if (mapped == null) {
                errors.add("判断题答案应为 对/错 或 正确/错误");
                return List.of();
            }
            return List.of(mapped);
        }
        if ("essay".equals(type)) {
            return List.of(trimmed);
        }
        List<String> keys = splitChoiceAnswer(trimmed);
        if (keys.isEmpty()) {
            errors.add("正确答案格式无效，单选填 A，多选填 AC 或 A,C");
            return List.of();
        }
        Set<String> optionKeys = optionKeySet(options);
        for (String key : keys) {
            if (!optionKeys.contains(key)) {
                errors.add("答案引用了未填写的选项 " + key);
            }
        }
        if ("singleChoice".equals(type) && keys.size() != 1) {
            errors.add("单选只能有一个正确答案");
        }
        if (keys.stream().distinct().count() != keys.size()) {
            errors.add("正确答案中不得重复填写同一选项");
        }
        if ("multipleChoice".equals(type) && keys.size() < 2) {
            errors.add("多选至少需要两个正确答案");
        }
        return keys;
    }

    static List<String> splitChoiceAnswer(String raw) {
        String compact = raw.replace(" ", "").replace("\u3000", "").toUpperCase(Locale.ROOT);
        compact = compact.replace("，", ",").replace("、", ",").replace(";", ",").replace("；", ",");
        if (compact.isEmpty()) {
            return List.of();
        }
        if (compact.contains(",")) {
            List<String> keys = new ArrayList<>();
            for (String part : compact.split(",")) {
                if (!part.isEmpty()) {
                    keys.add(part);
                }
            }
            return keys.stream().allMatch(k -> k.length() == 1 && k.charAt(0) >= 'A' && k.charAt(0) <= 'F')
                    ? keys : List.of();
        }
        if (CHOICE_LETTERS.matcher(compact).matches()) {
            List<String> keys = new ArrayList<>();
            for (int i = 0; i < compact.length(); i++) {
                keys.add(String.valueOf(compact.charAt(i)));
            }
            return keys;
        }
        return List.of();
    }

    private static String mapTrueFalseAnswer(String raw) {
        String value = raw.replace(" ", "").replace("\u3000", "").trim();
        return switch (value) {
            case "对", "正确", "true", "TRUE", "A" -> "A";
            case "错", "错误", "false", "FALSE", "B" -> "B";
            default -> null;
        };
    }

    static String sequentialKeysError(List<Map<String, Object>> options) {
        for (int i = 0; i < options.size(); i++) {
            String expected = String.valueOf((char) ('A' + i));
            String actual = String.valueOf(options.get(i).get("key"));
            if (!expected.equals(actual)) {
                return "选项编号必须从 A 起连续，实际为 " + actual;
            }
        }
        return null;
    }

    private static Set<String> optionKeySet(List<Map<String, Object>> options) {
        return options.stream().map(o -> String.valueOf(o.get("key"))).collect(Collectors.toSet());
    }

    static List<Map<String, Object>> trueFalseOptions() {
        return List.of(option("A", "正确"), option("B", "错误"));
    }

    static Map<String, Object> option(String key, String text) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("key", key);
        map.put("text", text);
        return map;
    }

    record SplitContent(String stem, List<Map<String, Object>> options) {
    }
}
