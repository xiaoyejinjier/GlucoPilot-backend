package com.threadfit.glucopilot.ai.support.lock;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import java.time.Instant;

/**
 * 计数窗口是否还开着。
 *
 * <p>这个判定的价值在于把「过期时刻已经过去」这种异常输入挡在 Redis 外面：
 * {@code PEXPIREAT} 收到过去时间戳会立刻删键，如果放进去，计数会永远是 1，额度形同虚设。
 */
class QuotaWindowTest {

    private static final Instant NOW = Instant.parse("2026-12-10T02:00:00Z");

    @Test
    void 未到期的窗口是开着的() {
        assertThat(QuotaWindow.isOpen(NOW.plusSeconds(1), NOW)).isTrue();
    }

    @Test
    void 恰好等于当前时刻算已结束() {
        // 边界取「已结束」：宁可少计一次，也不要往过去的时间戳上写过期
        assertThat(QuotaWindow.isOpen(NOW, NOW)).isFalse();
    }

    @Test
    void 已经过去的窗口是关着的() {
        assertThat(QuotaWindow.isOpen(NOW.minusSeconds(1), NOW)).isFalse();
    }

    @Test
    void 没有过期时刻视为关着() {
        assertThat(QuotaWindow.isOpen(null, NOW)).isFalse();
    }
}
