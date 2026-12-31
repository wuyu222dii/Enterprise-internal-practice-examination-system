package com.examsystem.modules.auth.sms;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SmsReceiptTest {
    @Test
    void onlyAnExplicitProviderAcceptanceCanIssueACode() {
        SmsReceipt.ALIYUN.check(200, "{\"Code\":\"OK\"}");
        SmsReceipt.TENCENT.check(200, "{\"Response\":{\"SendStatusSet\":[{\"Code\":\"Ok\"}]}}");
        SmsReceipt.WEBHOOK.check(202, "{\"success\":true}");
        assertThatThrownBy(() -> SmsReceipt.ALIYUN.check(200, "{\"Code\":\"Denied\",\"Message\":\"OK\"}"))
                .hasMessage("SMS rejected");
        assertThatThrownBy(() -> SmsReceipt.TENCENT.check(200, "{\"Response\":{\"Error\":{}}}"))
                .hasMessage("SMS rejected");
        assertThatThrownBy(() -> SmsReceipt.WEBHOOK.check(200, "{\"success\":\"true\"}"))
                .hasMessage("SMS malformed");
        assertThatThrownBy(() -> SmsReceipt.WEBHOOK.check(503, "{\"success\":true}"))
                .hasMessage("SMS http");
    }
}
