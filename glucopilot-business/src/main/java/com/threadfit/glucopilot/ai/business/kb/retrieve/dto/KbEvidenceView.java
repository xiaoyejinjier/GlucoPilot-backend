package com.threadfit.glucopilot.ai.business.kb.retrieve.dto;

/**
 * 「展开一条原文」的结果（T4 的 {@code get_kb_evidence}）。
 *
 * <p>与 {@link KbPassage} 的区别只在<b>长度与用途</b>：{@code KbPassage.text} 是进 prompt 的
 * 截断片段（≤400 字），而这里是给"用户追问细节"用的整块正文（≤4000 字），
 * 同样带出处与版本，便于模型继续标引用。
 *
 * @param chunkId    块 id（就是检索结果里的 {@code items[].chunkId}）
 * @param docId      文档 id
 * @param title      文档标题
 * @param category   MEDICAL / PRODUCT
 * @param section    小节路径（{@code headingPath}）
 * @param appVersionLabel 说明书版本标签，医学文档为 null
 * @param text       整块正文（可能已截断，见 {@code truncated}）
 * @param truncated  是否被截断
 * @param tokenEstimate 整块正文的估算 token
 * @param citation   引用串，形状与检索结果里的 {@code citation} 一致
 * @param note       给模型的一句提示（「这是全文，回答时仍要标出处」）
 */
public record KbEvidenceView(long chunkId,
                            long docId,
                            String title,
                            String category,
                            String section,
                            String appVersionLabel,
                            String text,
                            boolean truncated,
                            int tokenEstimate,
                            String citation,
                            String note) {

    /** 展开正文的长度上限：够回答「原文怎么写的」，又不至于把上下文撑爆。 */
    public static final int MAX_TEXT_CHARS = 4000;

    /** 给模型的口径说明：全文也不改变"必须标出处、不得外推"的要求。 */
    public static final String NOTE = "以下是该块全文。回答时仍要标出处（标题+小节），"
            + "不要超出这段原文做推断；原文没写的，就说没写。";
}
