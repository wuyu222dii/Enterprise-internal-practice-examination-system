package com.examsystem.modules.reminder;

import com.examsystem.common.JsonHelper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Map;

/** One approved one-time template for an exam time reminder. No phone number or grades. */
@Component
public class WechatReminderGateway {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final String appId, appSecret, template, titleKey, timeKey, noteKey;
    private final boolean simulated;
    private final DateTimeFormatter time;
    private String token;
    private Instant expires = Instant.EPOCH;

    public WechatReminderGateway(Environment environment,
            @Value("${exam.wechat.app-id:}") String appId, @Value("${exam.wechat.app-secret:}") String appSecret,
            @Value("${exam.wechat.mock-openid:false}") boolean mock,
            @Value("${EXAM_WECHAT_REMINDER_TEMPLATE:}") String template,
            @Value("${EXAM_WECHAT_REMINDER_TITLE:thing1}") String titleKey,
            @Value("${EXAM_WECHAT_REMINDER_TIME:time2}") String timeKey,
            @Value("${EXAM_WECHAT_REMINDER_NOTE:thing3}") String noteKey,
            @Value("${exam.display.timezone:Asia/Shanghai}") String timezone) {
        this.appId = appId;
        this.appSecret = appSecret;
        this.simulated = mock && environment.getActiveProfiles().length > 0 &&
                Arrays.stream(environment.getActiveProfiles()).allMatch(p -> p.equals("test") || p.equals("local"));
        this.template = (simulated || (!mock && !appId.isBlank() && !appSecret.isBlank())) ? template.strip() : "";
        this.titleKey = titleKey;
        this.timeKey = timeKey;
        this.noteKey = noteKey;
        this.time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.of(timezone));
    }

    String template() { return template; }

    String send(String openId, String examId, String title, String event, Instant at) throws IOException, InterruptedException {
        if (template.isEmpty()) return "disabled";
        String summary = title.replaceAll("\\s+", " ").strip();
        if (summary.codePointCount(0, summary.length()) > 20) summary = summary.substring(0, summary.offsetByCodePoints(0, 20));
        var fields = Map.of(titleKey, Map.of("value", summary), timeKey, Map.of("value", time.format(at)),
                noteKey, Map.of("value", event.equals("start") ? "即将开考，请使用内网电脑" : "即将停止开卷，请使用内网电脑"));
        if (simulated) return "simulated";
        var result = post("message/subscribe/send?access_token=" + URLEncoder.encode(accessToken(), StandardCharsets.UTF_8),
                Map.of("template_id", template, "touser", openId, "data", fields,
                        "page", "pages/exam-detail/exam-detail?reminder=1&id=" + examId));
        String code = String.valueOf(result.get("errcode"));
        if ("40001".equals(code) || "42001".equals(code)) invalidateToken();
        return "0".equals(code) ? "sent" : "rejected";
    }

    private synchronized void invalidateToken() { expires = Instant.EPOCH; }

    private synchronized String accessToken() throws IOException, InterruptedException {
        if (Instant.now().isBefore(expires)) return token;
        var result = post("stable_token", Map.of("grant_type", "client_credential", "appid", appId,
                "secret", appSecret, "force_refresh", false));
        if (!(result.get("access_token") instanceof String value) || value.isBlank()
                || !(result.get("expires_in") instanceof Number ttl)) throw new IOException("Token unavailable");
        expires = Instant.now().plusSeconds(Math.max(0, ttl.longValue() - 120));
        return token = value;
    }

    private Map<String, Object> post(String path, Object body) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("https://api.weixin.qq.com/cgi-bin/" + path))
                .timeout(Duration.ofSeconds(5)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonHelper.toJson(body))).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new IOException("WeChat HTTP failure");
        return JsonHelper.toMap(response.body());
    }
}
