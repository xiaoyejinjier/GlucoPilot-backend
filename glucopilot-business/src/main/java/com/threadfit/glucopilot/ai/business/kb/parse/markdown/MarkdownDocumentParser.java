package com.threadfit.glucopilot.ai.business.kb.parse.markdown;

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
import com.threadfit.glucopilot.ai.business.kb.parse.support.MarkdownScanner;
import com.threadfit.glucopilot.ai.business.kb.parse.support.TextDecoder;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Markdown 解析器：解码 + 交给 {@link MarkdownScanner} 状态机。
 *
 * <h2>为什么 Markdown 反而是最容易做对的格式</h2>
 * 它自带显式结构标记（{@code #}、```、{@code |}），不用猜字号、不用猜样式，
 * 所以它是知识库的第一个试点格式——同样的切片算法在 md 上先验证，再去啃 PDF。
 */
@Component
    /**
     * <p>Markdown 解析：手写状态机（围栏代码块 / ATX 标题 / setext 标题 / 表格 / 图片 / 列表 / 引用）。</p>
     * <p>为什么不用一串正则：代码块里可能有"看起来像标题"的行，正则逐条应用会把代码切断；
     * 状态机保证"在代码块里一律不当标题"。表格按 GFM 规则补齐列数，短行补空、长行截断。</p>
     */
public class MarkdownDocumentParser implements DocumentParser {

    @Override
    /** {@inheritDoc} */
    public DocumentFormat format() {
        return DocumentFormat.MARKDOWN;
    }

    @Override
    /** {@inheritDoc} */
    /**
     * 本格式的实现要点：解码 → 规范化 → 手写状态机扫描（围栏代码块内不识别标题）。
     * <p>标题层级取 ATX 的井号数或 setext 的 1/2 级；表格按 GFM 补齐列数；
     * 全文没有标题时补 {@link ParseWarning.Code#NO_HEADINGS}。</p>
     * @param source 数据来源（`kb_doc_version.source_type`：UPLOAD / MANUAL / URL）
     */
    public ParsedDocument parse(ParseSource source) {
        long started = System.currentTimeMillis();
        TextDecoder.Decoded decoded = TextDecoder.decode(source.bytes());
        String text = TextNormalizer.normalize(decoded.text());
        if (text.isEmpty()) {
            throw new ParserException(ParseFailureCode.EMPTY_DOCUMENT, "文档没有可提取的文字");
        }

        MarkdownScanner.ScanResult scanned = MarkdownScanner.scan(text);
        List<Block> blocks = new ArrayList<>(scanned.blocks());
        if (blocks.isEmpty()) {
            throw new ParserException(ParseFailureCode.EMPTY_DOCUMENT, "文档没有可提取的内容");
        }

        List<ParseWarning> warnings = new ArrayList<>(decoded.warnings());
        warnings.addAll(scanned.warnings());
        int headings = (int) blocks.stream().filter(b -> b instanceof Block.Heading).count();
        if (headings == 0) {
            warnings.add(ParseWarning.of(ParseWarning.Code.NO_HEADINGS,
                    "没有识别出任何标题，切片将按长度进行——建议补充 # 标题"));
        }

        ParseStats stats = ParseStats.simple(blocks.size(), headings, TextNormalizer.charCount(text),
                decoded.charset().name()).withElapsed(System.currentTimeMillis() - started);
        String title = scanned.title().isEmpty() && source.fileName() != null
                ? source.fileName() : scanned.title();
        return new ParsedDocument(title, DocumentFormat.MARKDOWN, blocks, stats, warnings);
    }
}
