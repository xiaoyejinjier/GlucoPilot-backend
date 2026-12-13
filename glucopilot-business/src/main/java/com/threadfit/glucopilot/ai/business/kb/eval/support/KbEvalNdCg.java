package com.threadfit.glucopilot.ai.business.kb.eval.support;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * 块级排序质量：nDCG@k（normalized Discounted Cumulative Gain）。
 *
 * <p>为什么块级还需要 nDCG，而不只看"命中了没有"：命中率是 0/1，只要有一个 grade≥1 的块进 topK
 * 就算满分；但用户读到的是<b>顺序</b>——必需的那段排第 5 和第 1，体验差一截。nDCG 同时表达
 * "有没有"和"排得靠不靠前"，这正是排序（RRF/重排）该被度量的地方。
 *
 * <h2>口径（写死在这里，避免各处自算）</h2>
 * <ul>
 *   <li>gain = {@code 2^grade - 1}：grade 2 → 3，grade 1 → 1，未标注 → 0。选指数增益是因为
 *       "必需"与"可替代"的价值不是线性的（差一块就答不全）。</li>
 *   <li>折扣 = {@code log2(i + 2)}，即第 1 位不折、第 2 位折 1/log2(3)……（业界常用的 log2 形式）。</li>
 *   <li>IDCG = 把所有已标注块按 grade 降序排满 k 个位置的 DCG。标注块少于 k 时按实际数量算——
 *       不能拿"满是 grade 2 的假想序列"当分母，否则标得少的题永远接近 0。</li>
 *   <li>k = 该轮 topK；未标注但被召回的块在 DCG 里按 gain 0 计（不惩罚"多召回一篇也说得通的文档"以外的噪声），
 *       因为它们直接降低了后续位置可用增益的折扣——这就是排序差的代价。</li>
 * </ul>
 *
 * <p>纯函数、无状态，便于单测复算：同一组输入必须得到同一个数，评测历史才有可比性。
 */
public final class KbEvalNdCg {

    private KbEvalNdCg() {
    }

    /**
     * 计算一条用例的 DCG。
     *
     * @param gradesInRankOrder 召回结果按名次排列的 grade 序列（未标注记 0）
     * @return DCG 值；空序列返回 0
     */
    public static double dcg(List<Integer> gradesInRankOrder) {
        double sum = 0;
        for (int i = 0; i < gradesInRankOrder.size(); i++) {
            sum += gain(gradesInRankOrder.get(i)) / log2(i + 2);
        }
        return sum;
    }

    /**
     * 计算理想排序的 DCG（分母）：把标注集合按 grade 降序排满 k 位。
     *
     * @param grades 该题全部标注的 grade（可含重复）
     * @param k      截断位数（该轮 topK）
     * @return IDCG；没有标注返回 0
     */
    public static double idcg(Collection<Integer> grades, int k) {
        if (grades == null || grades.isEmpty() || k <= 0) {
            return 0;
        }
        List<Integer> sorted = new ArrayList<>(grades);
        sorted.sort(Comparator.reverseOrder());
        List<Integer> top = new ArrayList<>();
        for (int i = 0; i < Math.min(k, sorted.size()); i++) {
            top.add(sorted.get(i));
        }
        return dcg(top);
    }

    /**
     * 计算一条用例的 nDCG@k。
     *
     * @param rankGrades 召回结果按名次排列的 grade 序列（未标注记 0）
     * @param allGrades  该题全部标注的 grade
     * @param k          截断位数
     * @return nDCG；没有标注或 IDCG 为 0 时返回 0（"没标注"由调用方单独统计，不能当"满分"）
     */
    public static double ndcg(List<Integer> rankGrades, Collection<Integer> allGrades, int k) {
        double ideal = idcg(allGrades, k);
        if (ideal <= 0) {
            return 0;
        }
        return Math.min(1.0, dcg(rankGrades) / ideal);
    }

    /**
     * 单档增益：{@code 2^grade - 1}。
     *
     * @param grade 标注档位（0 未标注 / 1 可替代 / 2 必需）
     * @return 增益值
     */
    public static double gain(Integer grade) {
        if (grade == null || grade <= 0) {
            return 0;
        }
        return Math.pow(2, grade) - 1;
    }

    private static double log2(double value) {
        return Math.log(value) / Math.log(2);
    }
}
