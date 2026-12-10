package com.threadfit.glucopilot.auth.support;

import static org.junit.jupiter.api.Assertions.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;

/** 验证环境边界及手机号脱敏，防止正式环境泄露验证码并保留本机调试能力。 */
class DevelopmentSmsCodeLoggerTest {
    private final Logger logger = (Logger) LoggerFactory.getLogger(DevelopmentSmsCodeLogger.class);

    private String capture(MockEnvironment environment, String phone) {
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        boolean additive = logger.isAdditive();
        logger.setAdditive(false);
        logger.addAppender(appender);
        try {
            new DevelopmentSmsCodeLogger(environment).logIssued(phone, "login", "123456");
            return appender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .collect(java.util.stream.Collectors.joining("\n"));
        } finally {
            logger.detachAppender(appender);
            logger.setAdditive(additive);
            appender.stop();
        }
    }

    @Test
    void productionOrUnknownProfilesNeverLogCodesEvenWhenDevelopmentIsAlsoPresent() {
        for (String production : new String[] {"prod", "production", "release"}) {
            var environment = new MockEnvironment();
            environment.setActiveProfiles("local", production);
            assertEquals("", capture(environment, "13800138000"));
        }
        assertEquals("", capture(new MockEnvironment(), "13800138000"));
        var staging = new MockEnvironment();
        staging.setActiveProfiles("staging");
        assertEquals("", capture(staging, "13800138000"));
    }

    @Test
    void explicitDevelopmentKeepsTestCodesAndMasksThePhone() {
        var environment = new MockEnvironment();
        environment.setActiveProfiles("dev", "local");
        String message = capture(environment, "13800138000");
        assertTrue(message.contains("code=123456"));
        assertTrue(message.contains("phone=*******8000"));
        assertFalse(message.contains("13800138000"));
    }

    @Test
    void defaultDevelopmentProfilesAndAnExplicitDisableSwitchAreRespected() {
        var environment = new MockEnvironment();
        environment.setDefaultProfiles("dev", "local");
        assertTrue(capture(environment, "13800138000").contains("code=123456"));
        environment.setProperty("auth.sms.log-codes", "false");
        assertEquals("", capture(environment, "13800138000"));
    }

    @Test
    void missingOrShortPhoneDoesNotAppearInPlainText() {
        var environment = new MockEnvironment();
        environment.setActiveProfiles("dev");
        assertTrue(capture(environment, null).contains("phone=****"));
        assertTrue(capture(environment, "1234").contains("phone=**** "));
    }
}
