package com.threadfit.glucopilot.ai.support.lock;

import com.threadfit.glucopilot.ai.config.properties.AiConcurrencyProperties;
import org.redisson.api.RPermitExpirableSemaphore;
import org.redisson.api.RedissonClient;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Redisson 租约实现：多实例共享的「有限名额 + 可跨线程释放」。
 *
 * <h2>为什么是 {@link RPermitExpirableSemaphore} 而不是 {@code RLock}</h2>
 * {@code RLock} 把持有者绑定到线程（构建期记录 threadId），{@code unlock()} 必须由同一线程调用，
 * 否则抛 {@code IllegalMonitorStateException}。我们的轮次锁在请求线程获取、在 SSE 终局的
 * Netty 线程释放，用 {@code RLock} 必然报错。许可信号量每次获取返回<b>独立的 permit id</b>，
 * 官方文档明确「每个许可有自己的 id，且只能用这个 id 释放」，任何线程拿这个 id 都能释放，
 * 正好对上原来的 token 语义。
 *
 * <h2>为什么显式给 leaseTime（不开看门狗）</h2>
 * 不带 leaseTime 的 {@code lock()} 才会启用看门狗续期，代价是每把锁一个后台续期任务；
 * 我们的租约是「一次生成的保护」，正常路径 60 秒内一定结束，给 90 秒固定租约比续期更简单，
 * 且与进程内实现原来的 {@code STALE_AFTER=5min} 语义一致（过期即视作持有者已死）。
 *
 * <h2>为什么 waitTime = 0</h2>
 * 抢不到就应该立刻告诉用户「这一条正在生成中」，而不是把他挂在这里等——排队会让超时表现更糟。
 *
 * <h2>「容量下发」与「占用名额」为什么分开</h2>
 * 信号量必须先有容量才能用（默认 0，{@code tryAcquire} 永远拿不到）。最初每次占用前都调
 * {@code trySetPermits}：语义没错（幂等），但有两个问题——每个请求多一次 Redis 往返；
 * 而且<b>键已存在时它什么都不做、也不报错</b>，配置从 8 调到 16 之后老键仍按 8 走，
 * 这种漂移没有任何痕迹。
 *
 * <p>现在把下发收进 {@link ProvisionedKeys}：同一 key 每个进程只下发一次，并且就在这一次上
 * 做漂移检测——能修的修（Redisson 支持 {@code addPermits} 扩容），修不了的告警
 * （缩容不能安全地收回已发出的许可，只能人工删键）。
 */
public class RedissonLeaseGuard extends RedissonSupport implements AiLeaseGuard {

    private final RedissonClient client;

    private final InMemoryLeaseGuard fallback;

    /** 已下发过容量的 key（有界 LRU，键带会话维度，不能无限增长）。 */
    private final ProvisionedKeys provisioned = new ProvisionedKeys();

    public RedissonLeaseGuard(RedissonClient client, AiConcurrencyProperties properties, InMemoryLeaseGuard fallback) {
        super(properties);
        this.client = client;
        this.fallback = fallback;
    }

    @Override
    public String tryAcquire(String key, int permits, Duration lease) {
        int capacity = Math.max(permits, 1);
        try {
            RPermitExpirableSemaphore semaphore = client.getPermitExpirableSemaphore(key);
            provision(semaphore, key, capacity);
            return semaphore.tryAcquire(0, lease.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            // 等 0 秒不该被 interrupt，但真被中断时要还回中断标记，别让它静默丢失
            Thread.currentThread().interrupt();
            return null;
        } catch (RuntimeException e) {
            if (shouldDegrade("lease.acquire", e)) {
                return fallback.tryAcquire(key, permits, lease);
            }
            throw e;
        }
    }

    @Override
    public boolean release(String key, String token) {
        if (token == null) {
            return false;
        }
        try {
            return client.getPermitExpirableSemaphore(key).tryRelease(token);
        } catch (RuntimeException e) {
            if (shouldDegrade("lease.release", e)) {
                return fallback.release(key, token);
            }
            throw e;
        }
    }

    @Override
    public int held(String key) {
        try {
            return client.getPermitExpirableSemaphore(key).acquiredPermits();
        } catch (RuntimeException e) {
            if (shouldDegrade("lease.held", e)) {
                return fallback.held(key);
            }
            throw e;
        }
    }

    /**
     * 每个 key 只在第一次用到时下发容量，并顺手检测配置漂移。
     *
     * @param semaphore 信号量
     * @param key       业务键（用于记忆「已下发」与告警去重）
     * @param capacity  当前配置的容量（≥1）
     */
    private void provision(RPermitExpirableSemaphore semaphore, String key, int capacity) {
        if (!provisioned.markIfAbsent(key)) {
            return;
        }
        try {
            if (semaphore.trySetPermits(capacity)) {
                return;
            }
            // 键已存在：把「现在真实的总容量」算出来再和配置比
            int current = semaphore.availablePermits() + semaphore.acquiredPermits();
            if (current < capacity) {
                semaphore.addPermits(capacity - current);
                warnOnce("lease.grow:" + key,
                        "租约容量已按新配置扩容：key={} {} → {}", key, current, capacity);
            } else if (current > capacity) {
                warnOnce("lease.shrink:" + key,
                        "租约容量大于当前配置，无法安全缩容（已发出的许可不能收回）："
                                + "key={} 现有={} 配置={}；需要缩容请人工删除该 key", key, current, capacity);
            }
        } catch (RuntimeException e) {
            // 下发没成功就不能记成「已下发」，否则这个 key 会一直按 0 容量工作（永远拿不到名额）
            provisioned.forget(key);
            throw e;
        }
    }
}
