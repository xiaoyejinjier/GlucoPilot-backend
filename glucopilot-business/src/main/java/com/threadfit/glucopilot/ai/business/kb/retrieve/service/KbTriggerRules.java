package com.threadfit.glucopilot.ai.business.kb.retrieve.service;

import java.util.List;

/**
 * 判断「这句话是不是明显需要查知识库」（T5）。
 *
 * <h2>为什么要有它</h2>
 * 只靠工具让模型自己决定要不要查，实测结果是一半的医学问题它不查就答（我们从 v5 提示词开始
 * 就要求"先查后答"，但提示词是软约束）。这里的判据是硬的：命中药物名、指标名、用药动作，
 * 或者出现症状/剂量/禁忌这类词，就先替它检索一次并把结果放进上下文——
 * <b>模型不需要决定要不要查</b>。
 *
 * <h2>为什么宁可多查一点</h2>
 * 一次检索的成本是 ~40ms 与几百 token；一次该查没查的代价是用户拿到没有出处的医学说法。
 * 但这个"宁可"有边界：只在命中词表时触发，不是每轮都查（每轮都查会打掉前缀缓存、
 * 也会让闲聊里冒出无关的知识片段）。
 */
public interface KbTriggerRules {

    /**
     * 触发判定。
     *
     * @param text 用户这一轮的原话
     * @return 命中时 {@code hit=true}，并带上命中的词（≤3 个）与命中原因（写日志与分片用）
     */
    Trigger decide(String text);

    /**
     * 判定结果。
     *
     * @param hit     是否触发预检索
     * @param reason  命中原因（{@code term} / {@code pattern} / {@code term+pattern} / {@code none}）
     * @param matched 命中的词表条目（最多 3 个，仅用于日志与提示）
     */
    record Trigger(boolean hit, String reason, List<String> matched) {

        /**
         * "永不触发"的规则，用于关闭预检索或降级。
         * @return 任何输入都返回不触发的规则
         */
        public static Trigger none() {
            return new Trigger(false, "none", List.of());
        }
    }
}
