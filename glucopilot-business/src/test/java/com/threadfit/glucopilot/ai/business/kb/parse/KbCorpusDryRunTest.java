package com.threadfit.glucopilot.ai.business.kb.parse;

import com.threadfit.glucopilot.ai.business.kb.chunk.ChunkOptions;
import com.threadfit.glucopilot.ai.business.kb.chunk.DraftChunk;
import com.threadfit.glucopilot.ai.business.kb.chunk.SectionChunker;
import com.threadfit.glucopilot.ai.business.kb.parse.markdown.MarkdownDocumentParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 语料入库前的干跑：用<b>真实</b>解析器与切片器把 {@code 知识库语料} 下的每一篇跑一遍。
 *
 * <h2>为什么要有这个测试</h2>
 * 知识库的召回质量一半取决于文档写法：标题层级是否完整、单节是否过短或过长、表格有没有被拆散。
 * 这些只有用生产同一套解析器跑一遍才看得见——运营在后台点「解析预览」看到的也是这个结果。
 * 语料目录不存在时跳过（CI 上没有这份语料，不能因此变红）。
 */
class KbCorpusDryRunTest {

    /** 语料根目录：产品说明与医学文档各一个子目录。 */
    private static final Path CORPUS = Path.of("E:\\dsh-workdir\\HealthCaring2.0\\知识库语料");

    private final ParserRegistry registry = new ParserRegistry(List.of(new MarkdownDocumentParser()));

    private final SectionChunker chunker = new SectionChunker();

    @Test
    @DisplayName("语料应能全部解析成块，且每篇切成 2~20 块、单块不超上限")
    void corpusShouldParseAndChunk() throws IOException {
        assumeTrue(Files.isDirectory(CORPUS), "语料目录不存在，跳过");
        List<Path> files = new ArrayList<>();
        try (var walk = Files.walk(CORPUS)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".md"))
                    .forEach(files::add);
        }
        files.sort(Comparator.comparing(Path::toString));
        assertThat(files).as("语料至少应有 8 篇").hasSizeGreaterThanOrEqualTo(8);

        StringBuilder report = new StringBuilder("\n文档 | 块 | 标题 | 字符 | 切片 | 最大token | 最小token\n");
        for (Path file : files) {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            ParsedDocument document = registry.parse(
                    new ParseSource(text.getBytes(StandardCharsets.UTF_8), file.getFileName().toString(), "text/markdown"));

            List<DraftChunk> chunks = chunker.chunk(document, ChunkOptions.defaults());
            int maxTokens = chunks.stream().mapToInt(DraftChunk::tokenEstimate).max().orElse(0);
            int minTokens = chunks.stream().mapToInt(DraftChunk::tokenEstimate).min().orElse(0);
            report.append(file.getFileName()).append(" | ").append(document.blocks().size()).append(" | ")
                    .append(document.headingCount()).append(" | ").append(document.stats().chars()).append(" | ")
                    .append(chunks.size()).append(" | ").append(maxTokens).append(" | ").append(minTokens).append('\n');

            assertThat(chunks).as("%s 的切片数", file.getFileName()).hasSizeBetween(2, 20);
            assertThat(maxTokens).as("%s 单块 token 不应超过上限", file.getFileName()).isLessThanOrEqualTo(600);
            // 每篇都必须有标题层级，否则 headingPath 为空、召回时没有任何上下文
            assertThat(document.headingCount()).as("%s 需要至少 2 个标题", file.getFileName())
                    .isGreaterThanOrEqualTo(2);
        }
        System.out.println(report);
    }
}
