package com.threadfit.glucopilot.ai.business.kb.eval.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 块级 nDCG 的口径测试。
 *
 * <p>为什么值得单独测：这个数会写进历史批次并与后续批次比较。公式改一位数（比如折扣写成
 * {@code log2(i+1)} 或 gain 用线性），所有历史数字都会静默变形，而且没人会立刻发现——
 * 必须把"已知输入的输出"钉死。
 */
class KbEvalNdCgTest {

    private static final double EPS = 1e-4;

    @Test
    @DisplayName("增益按 2^grade-1 映射：必需=3、可替代=1、未标注=0")
    void gainMapsGradesExponentially() {
        assertThat(KbEvalNdCg.gain(2)).isEqualTo(3.0);
        assertThat(KbEvalNdCg.gain(1)).isEqualTo(1.0);
        assertThat(KbEvalNdCg.gain(0)).isZero();
        assertThat(KbEvalNdCg.gain(null)).isZero();
    }

    @Test
    @DisplayName("DCG 对排位打折：同一个必需块排第一得 3.0，排第二只有约 1.89")
    void dcgDiscountsByRank() {
        assertThat(KbEvalNdCg.dcg(List.of(2))).isEqualTo(3.0);
        assertThat(KbEvalNdCg.dcg(List.of(0, 2))).isCloseTo(3 / Math.log(3) * Math.log(2), org.assertj.core.data.Offset.offset(EPS));
        assertThat(KbEvalNdCg.dcg(List.of(2, 0))).isEqualTo(3.0);
        assertThat(KbEvalNdCg.dcg(List.of())).isZero();
    }

    @Test
    @DisplayName("IDCG 按标注降序排满 k 位；标注少于 k 时按实际数量算")
    void idcgUsesActualLabelCount() {
        double single = KbEvalNdCg.idcg(List.of(1), 5);
        assertThat(single).isEqualTo(1.0);
        double both = KbEvalNdCg.idcg(List.of(1, 2), 5);
        assertThat(both).isCloseTo(3 + 1 / Math.log(3) * Math.log(2), org.assertj.core.data.Offset.offset(EPS));
        assertThat(KbEvalNdCg.idcg(List.of(), 5)).isZero();
        assertThat(KbEvalNdCg.idcg(List.of(2), 0)).isZero();
    }

    @Test
    @DisplayName("nDCG：必需块排第一为 1.0，排第二明显更低；没有标注返回 0（不是 1）")
    void ndcgRewardsOrderingAndTreatsUnlabeledAsZero() {
        List<Integer> labels = List.of(2, 1);
        assertThat(KbEvalNdCg.ndcg(List.of(2, 1), labels, 5)).isCloseTo(1.0, org.assertj.core.data.Offset.offset(EPS));
        double second = KbEvalNdCg.ndcg(List.of(1, 2), labels, 5);
        assertThat(second).isLessThan(1.0);
        assertThat(second).isGreaterThan(0.5);
        assertThat(KbEvalNdCg.ndcg(List.of(0), List.of(), 5)).isZero();
        // 未标注但被召回的块只吃折扣、不产生增益
        assertThat(KbEvalNdCg.ndcg(List.of(0, 2), labels, 5))
                .isLessThan(KbEvalNdCg.ndcg(List.of(2, 0), labels, 5));
    }

    @Test
    @DisplayName("nDCG 上限为 1：标注块全被召回且都在前面时不会超过 1")
    void ndcgIsCappedAtOne() {
        assertThat(KbEvalNdCg.ndcg(List.of(2, 1, 0), List.of(2, 1), 3)).isLessThanOrEqualTo(1.0);
    }
}
