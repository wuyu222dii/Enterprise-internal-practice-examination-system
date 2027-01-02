package com.examsystem.modules.auth.sms;

import com.examsystem.common.JsonHelper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

final class SmsWebhookClient {

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private SmsWebhookClient() {
    }

    static boolean send(String webhookUrl, String phone, String purpose, String code) {
        if (webhookUrl == null || webhookUrl.isBlank()) {
            return false;
        }
        try {
            URI endpoint = URI.create(webhookUrl.trim());
            if (!"https".equalsIgnoreCase(endpoint.getScheme())) {
                throw new IllegalStateException("SMS webhook must use HTTPS");
            }
            String json = JsonHelper.toJson(Map.of(
                    "phone", phone,
                    "purpose", purpose,
                    "code", code
            ));
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            SmsReceipt.WEBHOOK.check(response.statusCode(), response.body());
            return true;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("SMS provider unavailable");
        }
    }
}
