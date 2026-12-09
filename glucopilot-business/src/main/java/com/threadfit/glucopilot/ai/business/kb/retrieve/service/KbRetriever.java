package com.threadfit.glucopilot.ai.business.kb.retrieve.service;

import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveQuery;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveResult;

/**
 * 在线检索的端口：调用方只关心「给我几块能引用的原文」，不关心召回怎么拼。
 *
 * <p>实现内部固定走这条路：双路召回（ngram 词法 + PG 向量）→ RRF 融合 → 回源校验（回 MySQL 确认版本仍可检索）
 * → 资格过滤（相关性下限）→ 配额裁剪（同文档最多 2 块、单块截断 400 字）→ 可选重排。
 * 查询改写、重排模型与评测各有自己的端口（{@code KbQueryRewriter} / {@code KbReranker} / 评测服务），不在这里。</p>
 *
 * <p>失败语义是 fail-closed 的：召回全空时返回空结果并带一句 {@code note}，让模型如实说「没收录」；
 * 向量那条路出问题只降级（{@code degraded=true} 且带原因），不抛给调用方——词法还能给出可用结果。</p>
 */
public interface KbRetriever {

    /**
     * 执行一次检索。
     *
     * @param query 检索条件：问句、可选类目、条数上限、受众；为 {@code null} 时按「无检索词」返回空结果
     * @return 片段、两路命中数、是否降级及原因、给模型的说明；不返回 {@code null}
     */
    KbRetrieveResult retrieve(KbRetrieveQuery query);
}
