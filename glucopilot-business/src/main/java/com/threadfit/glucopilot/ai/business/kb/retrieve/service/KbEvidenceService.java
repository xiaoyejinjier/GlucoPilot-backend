package com.threadfit.glucopilot.ai.business.kb.retrieve.service;

import com.threadfit.glucopilot.ai.business.kb.retrieve.dto.KbEvidenceView;

/**
 * 展开检索结果里的一条原文（T4）。
 *
 * <h2>为什么要限制「本会话最近一次检索的 top 集合」</h2>
 * 工具一旦能按 {@code chunkId} 任意取正文，它就变成了"绕过检索、按 id 遍历知识库"的后门：
 * 模型（或被注入的提示）可以拿 1、2、3 逐个 id 试出整库内容——包括当前用户不该看到的受众范围。
 * 所以这里只允许展开<b>本次会话最近一次检索确实返回过</b>的块：那是模型已经看过的内容，
 * 展开它不增加任何新的可见面。
 *
 * <h2>为什么要重新校验可见性</h2>
 * 检索到展开之间可能隔了几秒，运营也可能在中间下线文档。回源再查一次
 * {@code review_state='PUBLISHED'} 与有效期，比"信任几秒前的检索结果"更安全——
 * 这与 {@code KbRetrieverImpl} 的回源校验是同一条纪律。
 *
 * <h2>失败语义</h2>
 * 一律抛 {@code BizException}（携带可读原因），由工具层翻成结构化错误交给模型。
 * 不返回 null、不返回空正文：模型拿到空正文会当成"原文是空的"，从而编造。
 */
public interface KbEvidenceService {

    /**
     * 展开一条原文。
     *
     * @param userId    当前用户（与 sessionId 一起定位"最近一次检索"）
     * @param sessionId 当前会话
     * @param chunkId   指定的块 id；可为 null（此时按 {@code citation} 在允许集合内匹配）
     * @param citation  引用串（检索结果里的 {@code citation}）；与 chunkId 至少给一个
     * @return 展开结果
     */
    KbEvidenceView open(Long userId, Long sessionId, Long chunkId, String citation);
}
