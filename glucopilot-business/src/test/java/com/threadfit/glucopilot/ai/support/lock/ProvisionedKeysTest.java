package com.threadfit.glucopilot.ai.support.lock;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * 「配置只下发一次」这个记忆体的语义。
 *
 * <p>它承担两件事：把 Redis 的配置下发从热路径上摘下来（每 key 每进程一次），
 * 以及给告警去重提供依据。因此这三条必须成立：同一个 key 只认第一次、忘了之后能重来、
 * 容量有界（键里带用户/会话维度，不能无限涨）。
 */
class ProvisionedKeysTest {

    @Test
    void 同一个键只有第一次登记成功() {
        ProvisionedKeys keys = new ProvisionedKeys();

        assertThat(keys.markIfAbsent("ai:round:7")).isTrue();
        assertThat(keys.markIfAbsent("ai:round:7")).isFalse();
        assertThat(keys.size()).isEqualTo(1);
    }

    @Test
    void 忘记之后可以重新登记() {
        ProvisionedKeys keys = new ProvisionedKeys();
        keys.markIfAbsent("ai:rate:7");

        keys.forget("ai:rate:7");

        // 下发失败时靠这一条兜底：不能因为「记过一次」就让这个 key 永远按 0 容量工作
        assertThat(keys.markIfAbsent("ai:rate:7")).isTrue();
        assertThat(keys.size()).isEqualTo(1);
    }

    @Test
    void 超过容量时挤掉最久未使用的键() {
        ProvisionedKeys keys = new ProvisionedKeys(2);
        keys.markIfAbsent("a");
        keys.markIfAbsent("b");

        // 访问 a，让它变成「最近使用」，于是 b 才是该被淘汰的那个
        keys.markIfAbsent("a");
        keys.markIfAbsent("c");

        assertThat(keys.size()).isEqualTo(2);
        assertThat(keys.markIfAbsent("a")).isFalse();
        assertThat(keys.markIfAbsent("c")).isFalse();
        assertThat(keys.markIfAbsent("b")).isTrue();
    }

    @Test
    void 容量小于一按一处理() {
        ProvisionedKeys keys = new ProvisionedKeys(0);
        keys.markIfAbsent("a");
        keys.markIfAbsent("b");

        assertThat(keys.size()).isEqualTo(1);
    }
}
