package com.threadfit.glucopilot.ai.business.kb.retrieve.dto;

import java.util.List;

/**
 * 一次检索的结果。
 *
 * @param passages     已排序、已过回源校验的命中（可能为空：知识库里确实没有）
 * @param lexicalHits  词法召回的条数（排查"为什么没命中"时先看这个）
 * @param vectorHits   向量召回的条数
 * @param degraded     向量那条路是否降级（没配向量模型 / PG 不可用 / 调 embedding 失败）
 * @param note         给模型看的一句话说明（空结果时告诉它"没收录"而不是让它硬编）
 */
public record KbRetrieveResult(List<KbPassage> passages,
                               int lexicalHits,
                               int vectorHits,
                               boolean degraded,
                               String note) {

    public static KbRetrieveResult empty(String note) {
        return new KbRetrieveResult(List.of(), 0, 0, false, note);
    }

    public boolean isEmpty() {
        return passages.isEmpty();
    }
}
