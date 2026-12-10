package com.threadfit.glucopilot.ai.support.lock;

import com.threadfit.glucopilot.ai.config.properties.AiConcurrencyProperties;
import org.redisson.api.RRateLimiter;
import org.redisson.api.RateIntervalUnit;
import org.redisson.api.RateLimiterConfig;
import org.redisson.api.RateType;
import org.redisson.api.RedissonClient;

import java.time.Duration;

/**
 * Redisson 限速实现：令牌桶，多实例共享。
 *
 * <h2>为什么不自己实现固定窗口</h2>
 * 固定窗口在边界会有「临界双倍」：窗口末秒发满 20 次、窗口首秒再发 20 次，两秒内放行 40 次。
 * 对「每分钟 20 次」这种成本闸，用户能明显感知到这种抖动（突然连续成功、然后突然被卡）。
 * Redisson 的 {@code RRateLimiter} 是令牌桶，天然把速率摊平。
 *
 * <h2>「速率下发」与「取令牌」为什么分开</h2>
 * {@code RRateLimiter} 不初始化时 {@code tryAcquire} 会抛「not configured」；而
 * {@code trySetRate} 只在键不存在时生效（内部 {@code HSETNX}）。原先每次取令牌前都调一遍
 * {@code trySetRate}，等于每个请求多一次往返，还把「配置改了」这件事彻底掩盖掉：
 * 键已存在时它返回 false，既不生效也不报错，{@code ai.concurrency.chat-per-minute}
 * 从 20 调到 30 之后老键仍按 20 走，只能靠人记得删 key。
 *
 * <p>现在下发只在「第一次用到这个 key」时做（{@link ProvisionedKeys}），并且在这一步用
 * {@code getConfig()} 与期望值比对：不一致就 {@code setRate} 覆盖并告警。注意 Redisson 的
 * {@code setRate} 只是改写配置字段，<b>不会重置已消耗的令牌</b>（见 redisson#5900），
 * 所以阈值调大的瞬间不会凭空补满令牌；要立刻生效可以等一个窗口，或删 key。
 */
public class RedissonRateGate extends RedissonSupport implements AiRateGate {

    private final RedissonClient client;

    private final InMemoryRateGate fallback;

    /** 已下发过速率的 key（键带用户维度，必须有界）。 */
    private final ProvisionedKeys provisioned = new ProvisionedKeys();

    public RedissonRateGate(RedissonClient client, AiConcurrencyProperties properties, InMemoryRateGate fallback) {
        super(properties);
        this.client = client;
        this.fallback = fallback;
    }

    @Override
    public boolean tryAcquire(String key, int permits, Duration interval) {
        int capacity = Math.max(permits, 1);
        // 与进程内实现对齐：Redis 侧同样不接受小于 1 秒的窗口（RRateLimiter 的时间片按毫秒传，
        // 但过小的窗口在令牌桶里没有意义，且会让单测被迫 sleep）
        long intervalMillis = Math.max(interval.toMillis(), 1000L);
        try {
            RRateLimiter limiter = client.getRateLimiter(key);
            provision(limiter, key, capacity, intervalMillis);
            // 一次请求消耗一个令牌；「每次问答算一次」的口径在这里，而不是在调用方
            return limiter.tryAcquire(1);
        } catch (RuntimeException e) {
            if (shouldDegrade("rate.acquire", e)) {
                return fallback.tryAcquire(key, permits, interval);
            }
            throw e;
        }
    }

    /**
     * 每个 key 只在第一次用到时下发速率配置，并检测漂移。
     *
     * @param limiter        限流器
     * @param key            业务键（含用户维度）
     * @param capacity       每个窗口允许的次数（≥1）
     * @param intervalMillis 窗口长度（毫秒，≥1000）
     */
    private void provision(RRateLimiter limiter, String key, int capacity, long intervalMillis) {
        if (!provisioned.markIfAbsent(key)) {
            return;
        }
        try {
            RateLimiterConfig config = limiter.getConfig();
            if (config == null) {
                limiter.trySetRate(RateType.OVERALL, capacity, intervalMillis, RateIntervalUnit.MILLISECONDS);
                return;
            }
            boolean same = config.getRateType() == RateType.OVERALL
                    && config.getRate() == capacity
                    && config.getRateInterval() == intervalMillis;
            if (same) {
                return;
            }
            limiter.setRate(RateType.OVERALL, capacity, intervalMillis, RateIntervalUnit.MILLISECONDS);
            warnOnce("rate.config:" + key,
                    "限流阈值已按新配置覆盖：key={} {}次/{}ms → {}次/{}ms（已消耗的令牌不会补回，"
                            + "要立即生效请删掉该 key）",
                    key, config.getRate(), config.getRateInterval(), capacity, intervalMillis);
        } catch (RuntimeException e) {
            provisioned.forget(key);
            throw e;
        }
    }
}
