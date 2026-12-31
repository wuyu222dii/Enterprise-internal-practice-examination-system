package com.examsystem.modules.question;

import java.util.regex.Pattern;

/** Text and line breaks only. Mathematical comparisons containing < or > are plain text. */
public final class QuestionText {
    private static final Pattern RICH_CONTENT = Pattern.compile(
            "(?i)</?[a-z][a-z0-9-]*(?:\\s+[^<>]*)?/?>|!\\[[^]\\r\\n]*]\\(|data:(?:image|audio|video|application)/|[\\p{Cc}&&[^\\r\\n\\t]]");

    private QuestionText() {}

    public static boolean isPlain(String text) {
        return text == null || !RICH_CONTENT.matcher(text).find();
    }
}
