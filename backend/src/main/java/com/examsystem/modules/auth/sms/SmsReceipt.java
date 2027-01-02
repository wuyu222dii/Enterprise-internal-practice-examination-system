package com.examsystem.modules.auth.sms;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import org.slf4j.LoggerFactory;

/** The send response confirms acceptance only. Never include response bodies or phone numbers in failures. */
enum SmsReceipt {
    ALIYUN, TENCENT, WEBHOOK;

    private static final ObjectReader JSON = new ObjectMapper().readerFor(JsonNode.class)
            .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    void check(int httpStatus, String payload) {
        if (httpStatus < 200 || httpStatus >= 300) {
            throw failure("http", httpStatus);
        }
        if (payload == null || payload.isBlank()) {
            throw failure("malformed", httpStatus);
        }
        JsonNode body;
        try {
            body = JSON.readValue(payload);
        } catch (JsonProcessingException ignored) {
            throw failure("malformed", httpStatus);
        }
        JsonNode status = switch (this) {
            case ALIYUN -> body.path("Code");
            case WEBHOOK -> body.path("success");
            case TENCENT -> {
                JsonNode response = body.path("Response");
                if (response.has("Error")) {
                    throw failure("rejected", httpStatus);
                }
                JsonNode statuses = response.path("SendStatusSet");
                if (!statuses.isArray() || statuses.size() != 1) {
                    throw failure("malformed", httpStatus);
                }
                yield statuses.path(0).path("Code");
            }
        };
        if (this == WEBHOOK ? !status.isBoolean() : !status.isTextual()) {
            throw failure("malformed", httpStatus);
        }
        boolean accepted = switch (this) {
            case ALIYUN -> "OK".equals(status.textValue());
            case TENCENT -> "Ok".equals(status.textValue());
            case WEBHOOK -> status.booleanValue();
        };
        if (!accepted) {
            throw failure("rejected", httpStatus);
        }
    }

    private IllegalStateException failure(String reason, int status) {
        LoggerFactory.getLogger(SmsReceipt.class).warn("SMS {} {} (HTTP {})", this, reason, status);
        return new IllegalStateException("SMS " + reason);
    }
}
