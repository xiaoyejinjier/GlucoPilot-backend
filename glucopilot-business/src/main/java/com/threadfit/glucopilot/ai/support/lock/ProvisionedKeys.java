package com.threadfit.glucopilot.ai.support.lock;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 「这个 key 的配置已经下发过」的进程内记忆。
 *
 * <h2>为什么需要它</h2>
 * Redisson 的信号量、限流器都是「先在 Redis 里建配置，再使用」的两段式对象：
 * <ul>
 *   <li>{@code RPermitExpirableSemaphore} 不初始化时可用许可为 0，{@code tryAcquire} 永远拿不到；</li>
 *   <li>{@code RRateLimiter} 不初始化时 {@code tryAcquire} 直接抛「not configured」。</li>
 * </ul>
 * 最初的实现把「初始化」和「使用」写在一起，每次调用都下发一遍配置。这在语义上没错
 * （两个 API 都是幂等的），但代价是<b>每个请求多一次 Redis 往返</b>，而且配置漂移永远
 * 不会被发现——键已存在时 {@code trySetPermits} / {@code trySetRate} 返回 false，
 * 什么都不做，也不报错。
 *
 * <h2>为什么不直接在启动时一次性初始化</h2>
 * 这些键<b>不是固定的</b>：租约键带会话维度（{@code ai:lease:chat-round:12345}）、
 * 限流键带用户维度（{@code ai:rate:chat:42}）。启动时无从枚举，只能在「第一次用到某个 key」
 * 时下发。能做的就是把这个「第一次」记下来，让后续调用不再重复下发，并把漂移检测放在
 * 这唯一的一次上。
 *
 * <h2>为什么是有界 LRU</h2>
 * 键里带用户/会话 id，长期运行会无限增长。这里只记「是否下发过」这么一点信息，
 * 丢掉也不会错（最多再下发一次，幂等），所以用 LRU 上限把它钉在可控内存内。
 * 用访问序（{@code accessOrder=true}）而不是插入序：正在被频繁使用的 key 该留下。
 */
final class ProvisionedKeys {

    /** 默认容量：够覆盖「一天内活跃的会话 + 用户」数量级。 */
    static final int DEFAULT_CAPACITY = 4096;

    private final Map<String, Boolean> seen;

    ProvisionedKeys() {
        this(DEFAULT_CAPACITY);
    }

    ProvisionedKeys(int capacity) {
        int limit = Math.max(capacity, 1);
        this.seen = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                return size() > limit;
            }
        });
    }

    /**
     * 标记「这个 key 要下发配置」；只有第一次调用返回 {@code true}。
     *
     * <p>并发语义是「最多一个线程看到 true」：{@code synchronizedMap} 保证 {containsKey + put}
     * 这一对操作原子，因此不会出现两个线程同时下发（多下发一次也无害，但没必要）。
     *
     * @param key 业务键（含命名空间）
     * @return 首次调用返回 {@code true}，此后同一 key 返回 {@code false}
     */
    boolean markIfAbsent(String key) {
        synchronized (seen) {
            // 用 get 而不是 containsKey：accessOrder 的 LinkedHashMap 只在 get/put 时刷新顺序，
            // containsKey 不会，否则「频繁使用的 key」会被当成最久未用而被淘汰。
            if (seen.get(key) != null) {
                return false;
            }
            seen.put(key, Boolean.TRUE);
            return true;
        }
    }

    /** 忘记某个 key：配置漂移修复失败、或需要重新下发时用。 */
    void forget(String key) {
        seen.remove(key);
    }

    /** 已记录的 key 数量（观测/测试用）。 */
    int size() {
        return seen.size();
    }
}
