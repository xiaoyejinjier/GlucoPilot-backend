package com.threadfit.glucopilot.ai.support.lock;

import com.threadfit.glucopilot.ai.config.properties.AiConcurrencyProperties;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Redisson 实现的共同部分：统一决定"Redis 出错时是降级还是抛出"。
 *
 * <h2>为什么降级默认开启</h2>
 * 这四类原语保护的是「成本」与「体验」：降级后退回进程内实现，等价于单实例部署时的行为，
 * 聊天仍然可用；而不降级意味着 Redis 抖一下整站不能聊天——用可用性换来的"绝不重复计费"，
 * 在还有 {@code uk_session_client_active} + 确定性 {@code client_msg_id} 兜底的前提下并不划算。
 *
 * <h2>为什么 WARN 要节流</h2>
 * Redis 整体不可用时，每个请求都会失败一次；不限流地打日志，日志会在几秒内被同样的堆栈刷满，
 * 反而把真正的第一条线索埋掉。这里按 60 秒一条输出。
 */
@Slf4j
abstract class RedissonSupport {

    private static final long WARN_INTERVAL_MILLIS = 60_000L;

    private final AiConcurrencyProperties properties;

    private final AtomicLong lastWarnAt = new AtomicLong();

    /** 已经告警过的 key：同一 key 的配置漂移只喊一次，避免按用户维度刷屏。 */
    private final ProvisionedKeys warned = new ProvisionedKeys(1024);

    protected RedissonSupport(AiConcurrencyProperties properties) {
        this.properties = properties;
    }

    /**
     * 同一个 key 只告警一次（用于「配置漂移」「时间窗口已结束」这类会被高频路径触发的异常情况）。
     *
     * <p>为什么不用日志框架自带的限流：这里要的是「每个 key 一次」，而不是「每分钟一次」；
     * 前者能让人看到「哪些 key 有问题」，后者只会把不同 key 的问题混成一团。
     *
     * @param key  用于去重的业务键
     * @param warn 告警内容（支持 {@code {}} 占位）
     * @param args 占位参数
     */
    protected void warnOnce(String key, String warn, Object... args) {
        if (warned.markIfAbsent(key)) {
            log.warn(warn, args);
        }
    }

    /** Redis 异常时的统一出口：降级返回 true（调用方走 fallback），否则原样抛出。 */
    protected boolean shouldDegrade(String operation, RuntimeException error) {
        if (!properties.isDegradeOnRedisError()) {
            throw error;
        }
        long now = System.currentTimeMillis();
        long last = lastWarnAt.get();
        if (now - last >= WARN_INTERVAL_MILLIS && lastWarnAt.compareAndSet(last, now)) {
            log.warn("Redis 不可用，AI 并发原语已退回进程内实现（{}）；多实例期间可能重复生成，"
                    + "由数据库唯一约束兜底", operation, error);
        }
        return true;
    }
}
