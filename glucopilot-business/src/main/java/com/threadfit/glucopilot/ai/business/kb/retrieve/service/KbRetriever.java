package com.threadfit.glucopilot.ai.business.kb.retrieve.service;

import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveQuery;
import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbRetrieveResult;

/**
 * 在线检索的唯一入口。
 *
 * <p>这一层的职责只有四件事：<b>双路召回</b>（ngram 词法 + PG 向量）、<b>融合排序</b>（RRF，只看名次）、
 * <b>回源校验</b>（回 MySQL 确认这些版本现在还能被检索）、<b>裁剪</b>（同文档最多 2 块、单块截断）。
 * 查询改写、重排模型、评测都在后续批次，不在这里。
 *
 * <p>失败语义（fail closed）：召回全空时返回空结果并带一句 {@code note}，让模型如实说"没收录"；
 * 向量那条路出问题只降级（{@code degraded=true}），不抛给调用方——词法还能给出可用结果。
 */
public interface KbRetriever {

    KbRetrieveResult retrieve(KbRetrieveQuery query);
}
