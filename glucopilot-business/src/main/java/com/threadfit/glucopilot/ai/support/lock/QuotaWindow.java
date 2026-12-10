package com.threadfit.glucopilot.ai.support.lock;

import java.time.Instant;

/**
 * 计数窗口的时间判定。
 *
 * <h2>为什么要单独抽一个类</h2>
 * 「过期时刻在过去」这件事在 Redis 侧的表现非常危险：{@code PEXPIREAT} 收到过去的时间戳会
 * <b>立刻删键</b>。如果代码把「窗口结束时刻」直接设进 {@code EXPIREAT}，一旦出现
 * 时钟回拨（或换成可注入时钟的测试）导致 {@code expireAt <= now}，每次自增都会把键删掉，
 * 计数永远是 1，每日额度形同虚设——而且这种 bug 在正常时钟下不会暴露。
 *
 * <p>所以判定放在应用侧，并且做成纯函数：可以单测，不依赖 Redis，也不依赖当前时间。
 */
final class QuotaWindow {

    private QuotaWindow() {
    }

    /**
     * 该窗口此刻是否还在计费区间内。
     *
     * @param expireAt 窗口结束时刻（含），例如「次日 00:00」
     * @param now      当前时刻
     * @return {@code true} 表示还能往这个窗口里计数；{@code false} 表示窗口已结束
     */
    static boolean isOpen(Instant expireAt, Instant now) {
        return expireAt != null && expireAt.isAfter(now);
    }
}
