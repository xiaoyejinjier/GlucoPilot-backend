package com.threadfit.glucopilot.ai.business.kb.eval.service;

import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbPassage;

import java.util.List;

/**
 * 答案层评测的「作答器」：给定问题与检索到的证据，让模型产出一段可判分的答案。
 *
 * <p>它与线上对话的区别必须记住：线上由 CHAT 场景经 16 个工具自行检索，评测里证据是**直接注入**的。
 * 因此它度量的是「证据给对了会写成什么样」，不度量「工具会不会被正确调用」。想测后者要用另一类用例
 * （工具调用轨迹）。</p>
 *
 * <p>实现约定：不抛异常。取不到提示词、模型超时、返回空，一律返回空文本，由编排层记成
 * {@code REFUSED_WRONG}（可答题没答出来）而不是让整批评测崩在半路。</p>
 */
public interface KbEvalAnswerer {

    /**
     * 一次作答的产物。
     *
     * @param text      模型答案正文；失败时为空串（不是 null）
     * @param modelCode 实际调用的模型编码，落库用于归因；取不到为空串
     */
    record Answer(String text, String modelCode) {

        /** 是否真的拿到了答案。 */
        public boolean ok() {
            return text != null && !text.isBlank();
        }
    }

    /**
     * 依据证据回答问题。
     *
     * @param question 评测用例的问题原文
     * @param passages 该用例检索到的 top-k 片段（可为空列表，此时应明确回答「没有收录」）
     * @return 作答产物，永不为 null
     */
    Answer answer(String question, List<KbPassage> passages);
}
