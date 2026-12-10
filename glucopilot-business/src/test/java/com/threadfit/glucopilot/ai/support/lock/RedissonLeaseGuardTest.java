package com.threadfit.glucopilot.ai.support.lock;

import static org.assertj.core.api.Assertions.assertThat;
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
import org.redisson.api.RPermitExpirableSemaphore;
import org.redisson.api.RedissonClient;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * 租约实现的容量下发与漂移处理。
 *
 * <p>三条性质：<b>容量只下发一次</b>（不再每个请求一次往返）、
 * <b>配置变大能自动扩容</b>（{@code addPermits}）、
 * <b>配置变小只告警不硬来</b>（已发出的许可收不回来，只能人工删键）。
 */
class RedissonLeaseGuardTest {

    private static final String KEY = "ai:round:7";

    private static final Duration LEASE = Duration.ofSeconds(90);

    private RedissonClient client;

    private RPermitExpirableSemaphore semaphore;

    private AiConcurrencyProperties properties;

    private InMemoryLeaseGuard fallback;

    private RedissonLeaseGuard guard;

    @BeforeEach
    void setUp() {
        client = mock(RedissonClient.class);
        semaphore = mock(RPermitExpirableSemaphore.class);
        properties = new AiConcurrencyProperties();
        fallback = new InMemoryLeaseGuard();
        guard = new RedissonLeaseGuard(client, properties, fallback);
        when(client.getPermitExpirableSemaphore(KEY)).thenReturn(semaphore);
    }

    @Test
    void 首次占用时下发容量并返回许可号() throws Exception {
        when(semaphore.trySetPermits(1)).thenReturn(true);
        when(semaphore.tryAcquire(0L, LEASE.toMillis(), TimeUnit.MILLISECONDS)).thenReturn("permit-1");

        String token = guard.tryAcquire(KEY, 1, LEASE);

        assertThat(token).isEqualTo("permit-1");
        verify(semaphore).trySetPermits(1);
    }

    @Test
    void 第二次占用不再重复下发容量() throws Exception {
        when(semaphore.trySetPermits(1)).thenReturn(true);
        when(semaphore.tryAcquire(anyLong(), anyLong(), any(TimeUnit.class))).thenReturn("permit-1");

        guard.tryAcquire(KEY, 1, LEASE);
        guard.tryAcquire(KEY, 1, LEASE);

        // 下发被收进 ProvisionedKeys：整个进程只做一次
        verify(semaphore, times(1)).trySetPermits(1);
        verify(semaphore, times(2)).tryAcquire(anyLong(), anyLong(), any(TimeUnit.class));
    }

    @Test
    void 键已存在且容量不足时自动扩容() throws Exception {
        when(semaphore.trySetPermits(4)).thenReturn(false);
        when(semaphore.availablePermits()).thenReturn(1);
        when(semaphore.acquiredPermits()).thenReturn(1);
        when(semaphore.tryAcquire(anyLong(), anyLong(), any(TimeUnit.class))).thenReturn("permit-1");

        guard.tryAcquire(KEY, 4, LEASE);

        // 现有 1+1=2，配置 4 → 补 2
        verify(semaphore).addPermits(2);
    }

    @Test
    void 键已存在且容量充足时不扩容也不报错() throws Exception {
        when(semaphore.trySetPermits(2)).thenReturn(false);
        when(semaphore.availablePermits()).thenReturn(6);
        when(semaphore.acquiredPermits()).thenReturn(2);
        when(semaphore.tryAcquire(anyLong(), anyLong(), any(TimeUnit.class))).thenReturn("permit-1");

        guard.tryAcquire(KEY, 2, LEASE);

        verify(semaphore, never()).addPermits(anyInt());
    }

    @Test
    void 抢不到名额时返回空并放行给调用方处理() throws Exception {
        when(semaphore.trySetPermits(1)).thenReturn(true);
        when(semaphore.tryAcquire(anyLong(), anyLong(), any(TimeUnit.class))).thenReturn(null);

        assertThat(guard.tryAcquire(KEY, 1, LEASE)).isNull();
    }

    @Test
    void 释放用许可号而不是当前线程() {
        when(semaphore.tryRelease("permit-9")).thenReturn(true);

        assertThat(guard.release(KEY, "permit-9")).isTrue();
        verify(semaphore).tryRelease("permit-9");
    }

    @Test
    void Redis不可用时退回进程内实现() throws Exception {
        when(semaphore.trySetPermits(1)).thenThrow(new IllegalStateException("redis down"));
        when(semaphore.tryAcquire(anyLong(), anyLong(), any(TimeUnit.class))).thenReturn(null);

        // 先让 Redis 侧失败一次，降级路径必须仍然抢得到名额
        assertThat(guard.tryAcquire(KEY, 1, LEASE)).isNotNull();
        assertThat(fallback.held(KEY)).isEqualTo(1);
    }
}
