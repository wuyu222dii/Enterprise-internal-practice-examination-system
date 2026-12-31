package com.examsystem.common;

/**
 * Prefix-escape Excel formula injection (SEC-03): values starting with {@code = + - @} become text.
 */
public final class ExcelCellHelper {

    private ExcelCellHelper() {
    }

    public static String sanitize(String value) {
        if (value == null || value.isEmpty()) {
            return value == null ? "" : value;
        }
        int index = 0;
        while (index < value.length() && (Character.isWhitespace(value.charAt(index))
                || Character.isSpaceChar(value.charAt(index)) || value.charAt(index) == '\uFEFF')) {
            index++;
        }
        if (index == value.length()) return value;
        char first = value.charAt(index);
        if (first == '=' || first == '+' || first == '-' || first == '@') {
            return "'" + value;
        }
        return value;
    }
}
