package com.threadfit.glucopilot.ai.business.kb.chunk;

/**
 * 切片策略：这一块为什么被这样切。
 *
 * <p>落到 {@code kb_chunk.strategy}，用途有三个：排查（"为什么这一段被切成 5 块"）、
 * 统计（表格块占比）、以及回滚（换了切片参数后按策略对比效果）。</p>
 */
public enum Strategy {

    /** 按标题分段切出来的正文块。 */
    SECTION,

    /** 表格块（整表或「表头 + 每 N 行」）。 */
    TABLE,

    /** 代码块（按行切）。 */
    CODE,

    /** 演示文稿式短块（一页/一屏为一节，暂未启用，保留给 PPT 解析）。 */
    SLIDE
}
