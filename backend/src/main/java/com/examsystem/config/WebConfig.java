package com.examsystem.config;

import com.examsystem.common.RequestIdFilter;
import com.examsystem.modules.auth.dto.LoginRequest;
import com.examsystem.modules.exam.dto.SaveAnswerRequest;
import jakarta.validation.Validator;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

@Configuration
public class WebConfig {

    private static final String LOCAL_ORIGINS = "http://localhost:*,http://127.0.0.1:*";
    private final List<String> allowedOriginPatterns;

    public WebConfig(
            @Value("${exam.cors.allowed-origin-patterns:" + LOCAL_ORIGINS + "}")
            String allowedOriginPatterns
    ) {
        List<String> patterns = Arrays.stream(allowedOriginPatterns.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        this.allowedOriginPatterns = patterns.isEmpty()
                ? List.of(LOCAL_ORIGINS.split(","))
                : patterns;
    }

    @Bean
    SmartInitializingSingleton initializeExamValidation(Validator validator) {
        // Include a list element so the first concurrent saves don't initialize its validator.
        return () -> {
            validator.validate(new LoginRequest("", "", "", null));
            validator.validate(new SaveAnswerRequest(List.of("A"), 1));
        };
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOriginPatterns(allowedOriginPatterns);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setExposedHeaders(List.of(RequestIdFilter.REQUEST_ID_HEADER));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    @Bean
    FilterRegistrationBean<RequestIdFilter> requestIdFilterRegistration(RequestIdFilter requestIdFilter) {
        FilterRegistrationBean<RequestIdFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(requestIdFilter);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registration.addUrlPatterns("/*");
        return registration;
    }
}
