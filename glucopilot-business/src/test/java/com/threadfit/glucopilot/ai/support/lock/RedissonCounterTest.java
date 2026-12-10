package com.threadfit.glucopilot.ai.support.lock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.threadfit.glucopilot.ai.config.properties.AiConcurrencyProperties;
import org.mockito.ArgumentCaptor;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RBucket;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.time.Instant;

/**
 * 计数器实现的行为约束。
 *
 * <p>重点不是「能自增」，而是三条容易退化的性质：
 * <b>窗口已结束时一个字节都不落 Redis</b>（否则过去的过期时刻会删键，额度永远为 1）、
 * <b>脚本参数正确</b>（一次往返、原子自增 + 按需挂过期）、
 * <b>只有脚本抛异常才降级</b>（避免「Redis 计一次、内存又计一次」的双计）。
 */
class RedissonCounterTest {

    private static final String KEY = "ai:quota:chat:1:20261210";

    private RedissonClient client;

    private RScript script;

    private RBucket<String> bucket;

    private AiConcurrencyProperties properties;

    private InMemoryCounter fallback;

    private RedissonCounter counter;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        client = mock(RedissonClient.class);
        script = mock(RScript.class);
        bucket = mock(RBucket.class);
        properties = new AiConcurrencyProperties();
        fallback = new InMemoryCounter();
        counter = new RedissonCounter(client, properties, fallback);
    }

    @Test
    void 窗口已结束时不落Redis且返回零() {
        long value = counter.increment(KEY, 1L, Instant.now().minusSeconds(60));

        assertThat(value).isZero();
        // 这条是这次重构的核心：过去的时间戳绝不进 Redis
        verifyNoInteractions(client);
    }

    @Test
    void 正常计数走一段脚本并原样返回结果() {
        when(client.getScript(StringCodec.INSTANCE)).thenReturn(script);
        when(script.<Long>eval(any(), anyString(), any(), anyList(), any(), any())).thenReturn(4L);

        long value = counter.increment(KEY, 1L, Instant.now().plusSeconds(3600));

        assertThat(value).isEqualTo(4L);
        ArgumentCaptor<Object> values = ArgumentCaptor.forClass(Object.class);
        verify(script).eval(eq(RScript.Mode.READ_WRITE), anyString(), eq(RScript.ReturnType.LONG),
                eq(java.util.List.of(KEY)), values.capture(), values.capture());
        // 步长与过期时刻是按位置传给 Lua 的：ARGV[1] 步长、ARGV[2] 过期毫秒
        assertThat(values.getAllValues().get(0)).isEqualTo(1L);
    }

    @Test
    void 脚本抛异常且允许降级时退回进程内实现() {
        when(client.getScript(StringCodec.INSTANCE)).thenThrow(new IllegalStateException("redis down"));

        long value = counter.increment(KEY, 1L, Instant.now().plusSeconds(3600));

        assertThat(value).isEqualTo(1L);
        assertThat(fallback.current(KEY)).isEqualTo(1L);
    }

    @Test
    void 脚本抛异常且不允许降级时向上抛() {
        properties.setDegradeOnRedisError(false);
        when(client.getScript(StringCodec.INSTANCE)).thenThrow(new IllegalStateException("redis down"));

        assertThatThrownBy(() -> counter.increment(KEY, 1L, Instant.now().plusSeconds(3600)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("redis down");
    }

    @Test
    void 读取计数时把空值与脏值都当零() {
        when(client.<String>getBucket(eq(KEY), any(StringCodec.class))).thenReturn(bucket);

        when(bucket.get()).thenReturn("7");
        assertThat(counter.current(KEY)).isEqualTo(7L);

        when(bucket.get()).thenReturn(null);
        assertThat(counter.current(KEY)).isZero();

        when(bucket.get()).thenReturn("oops");
        assertThat(counter.current(KEY)).isZero();
    }

    @Test
    void 读取计数不会顺手写Redis() {
        when(client.<String>getBucket(eq(KEY), any(StringCodec.class))).thenReturn(bucket);
        when(bucket.get()).thenReturn("3");

        counter.current(KEY);

        verify(client, never()).getScript(any(StringCodec.class));
    }
}
