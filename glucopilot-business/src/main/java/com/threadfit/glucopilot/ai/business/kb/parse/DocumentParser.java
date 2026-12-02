package com.threadfit.glucopilot.ai.business.kb.parse;

/**
 * 单个格式的解析器。
 *
 * <p>实现必须是<b>纯函数</b>：不读数据库、不调模型、不依赖 Spring 上下文、不改入参字节数组。
 * 这样同一份文件可以随时重放（重试、评测、换切片参数重算），并且可以在单测里用内存夹具跑。</p>
 *
 * <p>失败要么抛 {@link ParserException}（带分类），要么正常返回一个可能带 warnings 的
 * {@link ParsedDocument}——不允许"返回 null 让调用方猜"。</p>
 */
public interface DocumentParser {

    /** 本解析器负责的格式。 */
    DocumentFormat format();

    /**
     * 解析。
     *
     * @param source 原始文档
     * @return 结构化结果（块序列 + 统计 + 警告）
     * @throws ParserException 解析失败，{@link ParserException#code()} 给出分类
     */
    ParsedDocument parse(ParseSource source);
}
