package com.threadfit.glucopilot.ai.support.lock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.threadfit.glucopilot.ai.config.properties.AiConcurrencyProperties;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RRateLimiter;
import org.redisson.api.RateIntervalUnit;
import org.redisson.api.RateLimiterConfig;
import org.redisson.api.RateType;
import org.redisson.api.RedissonClient;

import java.time.Duration;

/**
 * 令牌桶的配置下发与漂移处理。
 *
 * <p>原来的写法是每次取令牌前都调 {@code trySetRate}：多余的一次往返，而且键已存在时它静默
 * 返回 false，于是「配置从 20 调到 30」永远不生效。现在改成「首次下发 + 漂移即覆盖」，
 * 并且这条用例把「已消耗的令牌不会被补回」也钉住（Redisson 的 {@code setRate} 只改配置字段）。
 */
class RedissonRateGateTest {

    private static final String KEY = "ai:rate:7";

    private static final Duration WINDOW = Duration.ofMinutes(1);

    private RedissonClient client;

    private RRateLimiter limiter;

    private AiConcurrencyProperties properties;

    private InMemoryRateGate fallback;

    private RedissonRateGate gate;

    @BeforeEach
    void setUp() {
        client = mock(RedissonClient.class);
        limiter = mock(RRateLimiter.class);
        properties = new AiConcurrencyProperties();
        fallback = new InMemoryRateGate();
        gate = new RedissonRateGate(client, properties, fallback);
        when(client.getRateLimiter(KEY)).thenReturn(limiter);
    }

    @Test
    void 首次取令牌时下发速率() {
        when(limiter.getConfig()).thenReturn(null);
        when(limiter.tryAcquire(1)).thenReturn(true);

        assertThat(gate.tryAcquire(KEY, 5, WINDOW)).isTrue();

        verify(limiter).trySetRate(RateType.OVERALL, 5, 60_000L, RateIntervalUnit.MILLISECONDS);
    }

    @Test
    void 第二次取令牌不再下发() {
        when(limiter.getConfig()).thenReturn(null);
        when(limiter.tryAcquire(anyLong())).thenReturn(true);

        gate.tryAcquire(KEY, 5, WINDOW);
        gate.tryAcquire(KEY, 5, WINDOW);

        verify(limiter, times(1)).trySetRate(any(), anyLong(), anyLong(), any());
    }

    @Test
    void 阈值一致时不覆盖配置() {
        when(limiter.getConfig()).thenReturn(new RateLimiterConfig(RateType.OVERALL, 60_000L, 5L));
        when(limiter.tryAcquire(1)).thenReturn(true);

        gate.tryAcquire(KEY, 5, WINDOW);

        verify(limiter, never()).setRate(any(), anyLong(), anyLong(), any());
        verify(limiter, never()).trySetRate(any(), anyLong(), anyLong(), any());
    }

    @Test
    void 阈值变了就覆盖配置() {
        when(limiter.getConfig()).thenReturn(new RateLimiterConfig(RateType.OVERALL, 60_000L, 5L));
        when(limiter.tryAcquire(1)).thenReturn(true);

        gate.tryAcquire(KEY, 9, WINDOW);

        verify(limiter).setRate(RateType.OVERALL, 9, 60_000L, RateIntervalUnit.MILLISECONDS);
    }

    @Test
    void 窗口过小按一秒处理() {
        when(limiter.getConfig()).thenReturn(null);
        when(limiter.tryAcquire(1)).thenReturn(true);

        gate.tryAcquire(KEY, 5, Duration.ofMillis(50));

        // 与进程内实现保持一致：小于 1 秒的窗口在令牌桶里没有意义
        verify(limiter).trySetRate(RateType.OVERALL, 5, 1_000L, RateIntervalUnit.MILLISECONDS);
    }

    @Test
    void 超限时如实返回false() {
        when(limiter.getConfig()).thenReturn(null);
        when(limiter.tryAcquire(1)).thenReturn(false);

        assertThat(gate.tryAcquire(KEY, 1, WINDOW)).isFalse();
    }

    @Test
    void Redis不可用时退回进程内实现() throws Exception {
        when(client.getRateLimiter(KEY)).thenThrow(new IllegalStateException("redis down"));

        // 降级实现有独立窗口，第一次必然放行
        assertThat(gate.tryAcquire(KEY, 3, WINDOW)).isTrue();
    }

    @Test
    void 不允许降级时向上抛() throws Exception {
        properties.setDegradeOnRedisError(false);
        when(client.getRateLimiter(KEY)).thenThrow(new IllegalStateException("redis down"));

        assertThatThrownBy(() -> gate.tryAcquire(KEY, 3, WINDOW))
                .isInstanceOf(IllegalStateException.class);
    }
}
