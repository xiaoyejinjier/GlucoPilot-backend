package com.threadfit.glucopilot.auth.support;

import lombok.RequiredArgsConstructor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;

/** 开发环境短信验证码日志，保留本机调试入口并对手机号脱敏。 生产、发布或未知环境不输出验证码；同时启用开发和生产配置时，优先禁止输出。 */
@Component
@RequiredArgsConstructor
public class DevelopmentSmsCodeLogger {
    private static final Logger LOG = LoggerFactory.getLogger(DevelopmentSmsCodeLogger.class);
    private static final Set<String> DEVELOPMENT_PROFILES = Set.of("dev", "local", "development");
    private static final Set<String> PRODUCTION_PROFILES = Set.of("prod", "production", "release");

    private final Environment environment;

    /** 只在明确的开发环境输出测试验证码，不影响验证码保存、有效期或登录校验。 */
    public void logIssued(String phone, String scene, String code) {
        String[] active = environment.getActiveProfiles();
        String[] profiles = active.length == 0 ? environment.getDefaultProfiles() : active;
        var normalized =
                Arrays.stream(profiles)
                        .map(profile -> profile.trim().toLowerCase(Locale.ROOT))
                        .toList();
        if (normalized.stream().anyMatch(PRODUCTION_PROFILES::contains)
                || normalized.stream().noneMatch(DEVELOPMENT_PROFILES::contains)
                || !environment.getProperty("auth.sms.log-codes", Boolean.class, true)) {
            return;
        }
        LOG.info("sms code phone={} scene={} code={}", maskedPhone(phone), scene, code);
    }

    /** 日志仅保留手机号末四位，短号码和缺失号码不输出原文。 */
    private String maskedPhone(String phone) {
        if (phone == null || phone.length() <= 4) {
            return "****";
        }
        return "*******" + phone.substring(phone.length() - 4);
    }
}
