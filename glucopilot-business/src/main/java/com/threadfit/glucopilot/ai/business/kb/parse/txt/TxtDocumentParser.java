package com.threadfit.glucopilot.ai.business.kb.parse.txt;

import com.threadfit.glucopilot.ai.business.kb.parse.Block;
import com.threadfit.glucopilot.ai.business.kb.parse.DocumentFormat;
import com.threadfit.glucopilot.ai.business.kb.parse.DocumentParser;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseFailureCode;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseSource;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseStats;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseWarning;
import com.threadfit.glucopilot.ai.business.kb.parse.ParsedDocument;
import com.threadfit.glucopilot.ai.business.kb.parse.ParserException;
import com.threadfit.glucopilot.ai.business.kb.parse.TextNormalizer;
import com.threadfit.glucopilot.ai.business.kb.parse.support.TextDecoder;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 纯文本解析器。
 *
 * <p>编码问题交给 {@link TextDecoder}（严格解码 + GBK 回退 + 明确失败），这里只做结构还原：
 * 空行分段、段内软换行折叠成空格。</p>
 *
 * <h2>为什么不做标题启发式</h2>
 * 纯文本没有样式信息，凭"行短"猜标题会同时命中表格行、目录行、署名行。
 * 产品决策（解析设计 P4）：TXT 一律按段落输出，标题由运营在预览页人工提升——
 * 人工一次操作，比让模型在每次检索时都被错误面包屑误导便宜得多。
 */
@Component
    /**
     * <p>纯文本解析：判编码 → 规范化换行与空白 → 按空行分段。</p>
     * <p>默认不做标题启发式：txt 没有结构信号，猜出来的标题会污染面包屑；
     * 只在"全文没有任何空行分段"时才退化成整篇一段。</p>
     */
public class TxtDocumentParser implements DocumentParser {

    /** 判定"二进制文件被误传"的控制字符占比阈值。 */
    private static final double BINARY_CONTROL_RATIO = 0.05;

    @Override
    /** {@inheritDoc} */
    public DocumentFormat format() {
        return DocumentFormat.TXT;
    }

    @Override
    /** {@inheritDoc} */
    /**
     * 本格式的实现要点：严格解码（UTF-8 → GBK → 报错）→ 规范化 → 按空行分段。
     * <p>刻意不做标题启发式：纯文本没有结构信号，猜出来的标题会污染面包屑；
     * 二进制特征（NUL 或大量控制字符）直接判 {@link ParseFailureCode#CORRUPTED}。</p>
     * @param source 数据来源（`kb_doc_version.source_type`：UPLOAD / MANUAL / URL）
     */
    public ParsedDocument parse(ParseSource source) {
        long started = System.currentTimeMillis();
        TextDecoder.Decoded decoded = TextDecoder.decode(source.bytes());
        String text = TextNormalizer.normalize(decoded.text());

        if (isBinary(text)) {
            throw new ParserException(ParseFailureCode.CORRUPTED,
                    "文件看起来不是文本（包含大量控制字符），请确认格式或另存为 txt");
        }
        if (text.isEmpty()) {
            throw new ParserException(ParseFailureCode.EMPTY_DOCUMENT, "文档没有可提取的文字");
        }

        List<Block> blocks = new ArrayList<>();
        for (String paragraph : text.split("\n\\s*\n")) {
            String body = TextNormalizer.normalizeLine(paragraph.replace('\n', ' '));
            if (!body.isEmpty()) {
                blocks.add(new Block.Paragraph(body, 1, ""));
            }
        }
        if (blocks.isEmpty()) {
            throw new ParserException(ParseFailureCode.EMPTY_DOCUMENT, "文档没有可提取的段落");
        }

        List<ParseWarning> warnings = new ArrayList<>(decoded.warnings());
        ParseStats stats = ParseStats.simple(blocks.size(), 0, TextNormalizer.charCount(text),
                decoded.charset().name()).withElapsed(System.currentTimeMillis() - started);
        String title = source.fileName() == null ? "" : source.fileName();
        return new ParsedDocument(title, DocumentFormat.TXT, blocks, stats, warnings);
    }

    private boolean isBinary(String text) {
        if (text.isEmpty()) {
            return false;
        }
        int control = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == 0) {
                return true;
            }
            if (c < 0x20 && c != '\n' && c != '\t') {
                control++;
            }
        }
        return (double) control / text.length() > BINARY_CONTROL_RATIO;
    }
}
