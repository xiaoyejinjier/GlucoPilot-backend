package com.threadfit.glucopilot.ai.support.lock;

import com.threadfit.glucopilot.ai.config.properties.AiConcurrencyProperties;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.time.Instant;
import java.util.List;

/**
 * Redisson 计数器实现：一段 Lua 完成「自增 + 首次挂过期」，并自带过期时间的自愈。
 *
 * <h2>为什么必须是一段 Lua</h2>
 * 最初的实现是 {@code addAndGet(delta)} 之后判断 {@code value == delta} 再 {@code expireAt}。
 * 这条路有两个真实故障：
 * <ol>
 *   <li><b>两步之间失败 → 键永不过期</b>。{@code INCRBY} 成功、{@code PEXPIREAT} 失败
 *       （网络抖动、进程在两步之间退出），键就成了没有 TTL 的永久键；此后每次自增
 *       {@code value != delta}，再也不会补设过期 → 用户额度<b>永久</b>耗尽，只能人工删键。</li>
 *   <li><b>过去的过期时刻会删键</b>。{@code PEXPIREAT} 收到过去的时间戳时 Redis 立刻删键，
 *       若时钟回拨导致 {@code expireAt <= now}，计数永远是 1，额度形同虚设。</li>
 * </ol>
 * 现在把自增、读 TTL、按需设置过期放进同一段脚本：一次往返、原子执行，不存在「自增成功但
 * 过期没设上」的中间态；并且用 {@code PTTL < 0}（键存在但无过期时间）作为<b>自愈条件</b>，
 * 任何历史遗留的无 TTL 键在下一次自增时都会被补上。
 *
 * <h2>为什么过期时刻的判定留在 Java 侧</h2>
 * 脚本里无法可靠地比较「服务器时间」与「调用方时间」——两者的时钟可能不同源。
 * 调用方本来就算得出这个窗口是否已经结束（{@link QuotaWindow#isOpen}），
 * 过去时刻一律不落 Redis：既不删键，也不计数（返回 0）。
 *
 * <h2>降级时的口径</h2>
 * 只有脚本调用抛异常才退回进程内实现。脚本是原子的，所以不存在「Redis 计了、内存又计」
 * 这种必现的双计；但如果响应在网络层丢失，仍可能两边各计一次——代价是用户少一次额度，
 * 比「Redis 挂了整站不能用」可接受。这条取舍写在这里，免得以后被当成 bug 又改回两步写法。
 */
public class RedissonCounter extends RedissonSupport implements AiCounter {

    /**
     * 自增 + 首次（或无 TTL 时）挂过期。
     *
     * <p>{@code ARGV[1]} 是步长，{@code ARGV[2]} 是过期时刻（epoch 毫秒）。
     * {@code PTTL} 返回 {@code -1} 表示键存在但没有过期时间、{@code -2} 表示键不存在；
     * 两种情况下都该补设，所以统一用 {@code < 0} 判断。
     */
    private static final String INCREMENT_SCRIPT = """
            local value = redis.call('INCRBY', KEYS[1], ARGV[1])
            local ttl = redis.call('PTTL', KEYS[1])
            if ttl < 0 then
              redis.call('PEXPIREAT', KEYS[1], ARGV[2])
            end
            return value
            """;

    private final RedissonClient client;

    private final InMemoryCounter fallback;

    public RedissonCounter(RedissonClient client, AiConcurrencyProperties properties, InMemoryCounter fallback) {
        super(properties);
        this.client = client;
        this.fallback = fallback;
    }

    @Override
    public long increment(String key, long delta, Instant expireAt) {
        if (!QuotaWindow.isOpen(expireAt, Instant.now())) {
            warnOnce("counter.window:" + key,
                    "计数窗口已结束仍被要求自增，本次不计入额度（key={}，expireAt={}）；"
                            + "通常意味着调用方算错了次日零点或本机时钟被回拨", key, expireAt);
            return 0L;
        }
        try {
            return client.getScript(StringCodec.INSTANCE).eval(
                    RScript.Mode.READ_WRITE,
                    INCREMENT_SCRIPT,
                    RScript.ReturnType.LONG,
                    List.of(key),
                    delta,
                    expireAt.toEpochMilli());
        } catch (RuntimeException e) {
            if (shouldDegrade("counter.increment", e)) {
                return fallback.increment(key, delta, expireAt);
            }
            throw e;
        }
    }

    @Override
    public long current(String key) {
        try {
            String raw = client.<String>getBucket(key, StringCodec.INSTANCE).get();
            return parse(raw);
        } catch (RuntimeException e) {
            if (shouldDegrade("counter.current", e)) {
                return fallback.current(key);
            }
            throw e;
        }
    }

    /**
     * 把 Redis 里的字符串值解析成长整数。
     *
     * @param raw 值（可能为 {@code null}，表示键不存在或已过期）
     * @return 数值；空值或非数字一律按 0 处理
     */
    private static long parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
