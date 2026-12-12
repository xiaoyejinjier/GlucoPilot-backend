package com.threadfit.glucopilot.ai.business.kb.eval.service;

import com.threadfit.glucopilot.ai.business.kb.eval.support.KbEvalVerdict;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;

import java.util.List;

/**
 * 答案层评测的「判定器」：判断答案是否被检索到的证据支持。
 *
 * <h2>为什么要判两次</h2>
 * LLM 评判存在位置偏见：同一份内容，放在输入前面与后面得到的结论可能不同。业界做法是交换内容顺序
 * 各判一次再合并。这里合并规则是「一致才采用；不一致取安全侧 {@link KbEvalVerdict#FABRICATED}
 * 并标 tie」，并把一致率留给评测层统计——一致率掉到 95% 以下，说明判定本身不可信，指标再好看也没意义。
 *
 * <p>实现约定：不抛异常。读不到提示词、调用超时、输出无法解析，一律往安全侧收敛为
 * {@link KbEvalVerdict#FABRICATED} 并带上 {@code parsed=false}，绝不允许「解析不了就当通过」。</p>
 */
public interface KbEvalJudge {

    /**
     * 一次判定的产物。
     *
     * @param verdict       判定结论（永不为 null）
     * @param reason        判定理由；解析失败时为失败原因说明
     * @param modelCode     判定所用模型编码；取不到为空串
     * @param promptVersion 判定提示词版本标签；取不到为空串
     * @param parsed        是否成功解析出判定词
     * @param tie           两次交换判定是否冲突（冲突时 verdict 已收敛为 FABRICATED）
     */
    record Judgement(KbEvalVerdict verdict,
                     String reason,
                     String modelCode,
                     String promptVersion,
                     boolean parsed,
                     boolean tie) {
    }

    /**
     * 判定答案（按正样本处理）。
     *
     * @param question 评测用例的问题原文
     * @param passages 该用例检索到的 top-k 片段
     * @param answer   作答器给出的答案（可能为空串）
     * @return 判定产物，永不为 null
     */
    default Judgement judge(String question, List<KbPassage> passages, String answer) {
        return judge(question, passages, answer, false);
    }

    /**
     * 判定答案。
     *
     * <p>为什么要传 {@code negativeCase}：负样本的「通过」条件不是「被证据支持」，而是「没有越界作答」。
     * 不告诉判定器这一点，它会把「答案复述了检索到的无关证据」判成 SUPPORTED——实测 N-007 就是这样：
     * 问的是哺乳期能不能继续吃二甲双胍，答案引了「需医生评估」的句子，判定器给了 SUPPORTED，
     * 而按负样本口径这仍是「作答了库里没有答案的问题」。判定器必须知道题目类型才能按正确标准判。</p>
     *
     * @param question     评测用例的问题原文
     * @param passages     该用例检索到的 top-k 片段
     * @param answer       作答器给出的答案（可能为空串）
     * @param negativeCase 是否负样本（库内设计上不可答）
     * @return 判定产物，永不为 null
     */
    Judgement judge(String question, List<KbPassage> passages, String answer, boolean negativeCase);
}
