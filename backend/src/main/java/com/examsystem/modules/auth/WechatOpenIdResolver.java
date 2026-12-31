package com.examsystem.modules.auth;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.JsonHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;

@Component
public class WechatOpenIdResolver {

    private static final Logger log = LoggerFactory.getLogger(WechatOpenIdResolver.class);

    private final boolean mockOpenId;
    private final boolean localOrTest;
    private final String appId;
    private final String appSecret;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    public WechatOpenIdResolver(
            Environment environment,
            @Value("${exam.wechat.mock-openid:false}") boolean mockOpenId,
            @Value("${exam.wechat.app-id:}") String appId,
            @Value("${exam.wechat.app-secret:}") String appSecret
    ) {
        this.mockOpenId = mockOpenId;
        String[] profiles = environment.getActiveProfiles();
        this.localOrTest = profiles.length > 0 && Arrays.stream(profiles)
                .allMatch(profile -> "local".equals(profile) || "test".equals(profile));
        this.appId = appId == null ? "" : appId.trim();
        this.appSecret = appSecret == null ? "" : appSecret.trim();
    }

    public String resolve(String code) {
        if (code == null || code.isBlank()) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "缺少微信登录 code", 422);
        }
        if (mockOpenId && localOrTest) {
            return "mp-" + Integer.toUnsignedString(code.hashCode(), 16);
        }
        if (mockOpenId || appId.isBlank() || appSecret.isBlank()) {
            throw BusinessException.of(ErrorCode.INTERNAL_ERROR, "微信登录服务未正确配置，请联系管理员", 503);
        }
        try {
            String url = "https://api.weixin.qq.com/sns/jscode2session"
                    + "?appid=" + URLEncoder.encode(appId, StandardCharsets.UTF_8)
                    + "&secret=" + URLEncoder.encode(appSecret, StandardCharsets.UTF_8)
                    + "&js_code=" + URLEncoder.encode(code, StandardCharsets.UTF_8)
                    + "&grant_type=authorization_code";
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(8))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("WeChat jscode2session HTTP {}", response.statusCode());
                throw BusinessException.of(ErrorCode.INTERNAL_ERROR, "微信登录服务暂不可用，请稍后重试", 502);
            }
            Map<String, Object> body = JsonHelper.toMap(response.body());
            if (!"0".equals(String.valueOf(body.getOrDefault("errcode", 0)))
                    || !(body.get("openid") instanceof String openId) || openId.isBlank() || openId.length() > 64) {
                throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "微信登录失败，请重试", 422);
            }
            return openId;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            // Exception messages can include the complete URL with the secret and login code.
            log.warn("WeChat jscode2session failed ({})", e.getClass().getSimpleName());
            throw BusinessException.of(ErrorCode.INTERNAL_ERROR, "微信登录服务暂不可用，请稍后重试", 502);
        }
    }
}
