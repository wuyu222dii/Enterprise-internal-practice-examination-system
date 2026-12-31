package com.examsystem.common.protection;

import com.examsystem.common.JsonHelper;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/** Shared by JPA and the one-time backfill. Keep JSON columns valid JSON, including in PostgreSQL. */
public enum ProtectedColumn {
    PHONE("employees", "phone", false),
    STANDARD("question_versions", "standard_answer", true),
    EXPLANATION("question_versions", "explanation", false),
    PREVIEW("import_tasks", "preview_json", true),
    CONFIRM_TOKEN("import_tasks", "confirm_token", false),
    PRACTICE("practice_answers", "answer_json", true),
    MOCK("mock_answers", "answer_json", true),
    EXAM("exam_answers", "answer_json", true),
    MOCK_DETAIL("mock_results", "detail_json", true),
    EXAM_DETAIL("exam_results", "detail_json", true),
    IDEMPOTENCY("idempotency_records", "response_json", true),
    // Old deployments may contain SMS rows. Current verification state lives in Redis.
    LEGACY_SMS_PHONE("sms_verifications", "phone", false),
    LEGACY_SMS_TOKEN("sms_verifications", "verification_token", false);

    final String table;
    final String column;
    final boolean json;

    ProtectedColumn(String table, String column, boolean json) {
        this.table = table;
        this.column = column;
        this.json = json;
    }

    String encode(FieldCipher cipher, String value) {
        if (value == null || !cipher.enabled()) return value;
        String encrypted = cipher.encrypt(table + "." + column, value);
        return json ? JsonHelper.toJson(encrypted) : encrypted;
    }

    String decode(FieldCipher cipher, String value) {
        if (value == null || !cipher.enabled()) return value;
        if (json) {
            if (!(JsonHelper.parse(value) instanceof String text)) {
                throw new IllegalStateException("Unprotected JSON in " + table + "." + column);
            }
            value = text;
        }
        return cipher.decrypt(table + "." + column, value);
    }

    private abstract static class Mapping implements AttributeConverter<String, String> {
        private final ProtectedColumn field;
        private final FieldCipher cipher;

        Mapping(ProtectedColumn field, FieldCipher cipher) {
            this.field = field;
            this.cipher = cipher;
        }

        @Override
        public String convertToDatabaseColumn(String value) { return field.encode(cipher, value); }

        @Override
        public String convertToEntityAttribute(String value) { return field.decode(cipher, value); }
    }

    @Converter public static class Phone extends Mapping {
        public Phone(FieldCipher cipher) { super(PHONE, cipher); }
    }
    @Converter public static class Standard extends Mapping {
        public Standard(FieldCipher cipher) { super(STANDARD, cipher); }
    }
    @Converter public static class Explanation extends Mapping {
        public Explanation(FieldCipher cipher) { super(EXPLANATION, cipher); }
    }
    @Converter public static class Preview extends Mapping {
        public Preview(FieldCipher cipher) { super(PREVIEW, cipher); }
    }
    @Converter public static class ConfirmToken extends Mapping {
        public ConfirmToken(FieldCipher cipher) { super(CONFIRM_TOKEN, cipher); }
    }
    @Converter public static class Practice extends Mapping {
        public Practice(FieldCipher cipher) { super(PRACTICE, cipher); }
    }
    @Converter public static class Mock extends Mapping {
        public Mock(FieldCipher cipher) { super(MOCK, cipher); }
    }
    @Converter public static class Exam extends Mapping {
        public Exam(FieldCipher cipher) { super(EXAM, cipher); }
    }
    @Converter public static class MockDetail extends Mapping {
        public MockDetail(FieldCipher cipher) { super(MOCK_DETAIL, cipher); }
    }
    @Converter public static class ExamDetail extends Mapping {
        public ExamDetail(FieldCipher cipher) { super(EXAM_DETAIL, cipher); }
    }
    @Converter public static class Idempotency extends Mapping {
        public Idempotency(FieldCipher cipher) { super(IDEMPOTENCY, cipher); }
    }
}
