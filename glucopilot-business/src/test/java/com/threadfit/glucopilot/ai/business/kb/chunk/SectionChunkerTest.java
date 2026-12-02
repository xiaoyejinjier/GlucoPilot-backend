package com.threadfit.glucopilot.ai.business.kb.chunk;

import com.threadfit.glucopilot.ai.business.kb.parse.Block;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 切片的三个不变量：面包屑进正文、相邻块按句重叠、内容相同则 hash 相同。
 */
class SectionChunkerTest {

    private final SectionChunker chunker = new SectionChunker();

    private List<Block> sample() {
        return List.of(
                new Block.Heading(1, "用药管理", 1, false),
                new Block.Paragraph("格列美脲每日一次，早餐后服用。", 1),
                new Block.Paragraph("二甲双胍每日两次，随餐服用。", 1),
                new Block.Heading(2, "低血糖处理", 2, false),
                new Block.Paragraph("立即口服 15g 葡萄糖，15 分钟后复测。", 2));
    }

    @Test
    @DisplayName("应按标题分节，并把面包屑前置进正文")
    void prefixesHeadingPath() {
        List<DraftChunk> chunks = chunker.chunk(sample());

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).content()).startsWith("用药管理\n").contains("格列美脲");
        assertThat(chunks.get(1).headingPath()).isEqualTo("用药管理 > 低血糖处理");
        assertThat(chunks.get(1).content()).startsWith("用药管理 > 低血糖处理\n");
    }

    @Test
    @DisplayName("块应记录页码范围与原始块下标")
    void recordsProvenance() {
        List<DraftChunk> chunks = chunker.chunk(sample());

        assertThat(chunks.get(0).pageFrom()).isEqualTo(1);
        assertThat(chunks.get(1).pageFrom()).isEqualTo(2);
        assertThat(chunks.get(1).blockFrom()).isGreaterThan(chunks.get(0).blockTo());
        assertThat(chunks.get(0).chunkIndex()).isZero();
        assertThat(chunks.get(1).chunkIndex()).isEqualTo(1);
    }

    @Test
    @DisplayName("同一输入切两次，hash 必须完全一致（重建索引不能产生无谓 diff）")
    void hashIsStable() {
        List<String> first = chunker.chunk(sample()).stream().map(DraftChunk::contentHash).toList();
        List<String> second = chunker.chunk(sample()).stream().map(DraftChunk::contentHash).toList();

        assertThat(first).isEqualTo(second).isNotEmpty();
    }

    @Test
    @DisplayName("改一个字的正文，hash 必须变；只改页码则不变")
    void hashTracksContentOnly() {
        String before = chunker.chunk(sample()).get(0).contentHash();
        String changed = chunker.chunk(List.of(
                new Block.Heading(1, "用药管理", 1, false),
                new Block.Paragraph("格列美脲每日两次，早餐后服用。", 1),
                new Block.Paragraph("二甲双胍每日两次，随餐服用。", 1),
                new Block.Heading(2, "低血糖处理", 2, false),
                new Block.Paragraph("立即口服 15g 葡萄糖，15 分钟后复测。", 2))).get(0).contentHash();
        String otherPage = chunker.chunk(List.of(
                new Block.Heading(1, "用药管理", 7, false),
                new Block.Paragraph("格列美脲每日一次，早餐后服用。", 7),
                new Block.Paragraph("二甲双胍每日两次，随餐服用。", 7),
                new Block.Heading(2, "低血糖处理", 9, false),
                new Block.Paragraph("立即口服 15g 葡萄糖，15 分钟后复测。", 9))).get(0).contentHash();

        assertThat(changed).isNotEqualTo(before);
        assertThat(otherPage).isEqualTo(before);
    }

    @Test
    @DisplayName("超过目标 token 应切成多块，且相邻块有句子级重叠")
    void splitsLongSectionWithOverlap() {
        List<Block> blocks = new ArrayList<>();
        blocks.add(new Block.Heading(1, "饮食原则", 1, false));
        for (int i = 0; i < 40; i++) {
            blocks.add(new Block.Paragraph("第" + i + "条：控制总热量，主食定量，多吃蔬菜。", 1));
        }

        List<DraftChunk> chunks = chunker.chunk(blocks, ChunkOptions.defaults());

        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(chunks).allSatisfy(chunk -> assertThat(chunk.tokenEstimate()).isLessThanOrEqualTo(900));
        // 重叠：后一块的开头应能在前一块结尾附近找到同样的句子
        String first = chunks.get(0).content();
        String secondBody = chunks.get(1).content().substring("饮食原则\n".length());
        String firstSentenceOfSecond = secondBody.split("。")[0] + "。";
        assertThat(first).contains(firstSentenceOfSecond);
    }

    @Test
    @DisplayName("表格整表保留；超限时按「表头 + 每 N 行」切并标注续页")
    void tableStaysWholeOrSplitsByHeader() {
        List<String> header = List.of("药品", "类别", "剂量", "备注");
        List<List<String>> rows = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            rows.add(List.of("药品" + i, "类别" + i, i + "mg", "备注内容稍微长一点点" + i));
        }
        List<Block> small = List.of(new Block.Heading(1, "剂量表", 1, false),
                new Block.Table(header, rows.subList(0, 1), 1, ""));
        List<Block> large = List.of(new Block.Heading(1, "剂量表", 1, false),
                new Block.Table(header, rows, 1, ""));

        assertThat(chunker.chunk(small)).hasSize(1);
        assertThat(chunker.chunk(small).get(0).strategy()).isEqualTo(Strategy.TABLE);

        List<DraftChunk> chunks = chunker.chunk(large);
        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk.strategy()).isEqualTo(Strategy.TABLE);
            assertThat(chunk.content()).contains("药品 | 类别 | 剂量 | 备注").contains("（续 ");
        });
    }

    @Test
    @DisplayName("代码块按整块保留，超限时按行切")
    void codeStaysWholeOrSplitsByLines() {
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            code.append("int value").append(i).append(" = ").append(i).append(";\n");
        }
        List<DraftChunk> chunks = chunker.chunk(List.of(
                new Block.Heading(1, "示例代码", 1, false),
                new Block.Code("java", code.toString(), 1)));

        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(chunks).allSatisfy(chunk -> assertThat(chunk.strategy()).isEqualTo(Strategy.CODE));
    }

    @Test
    @DisplayName("字符数超过上限时应硬切并带 warning")
    void hardCutsByChars() {
        String longText = "无标点长串".repeat(80);
        ChunkOptions options = new ChunkOptions(100, 120, 20, 10, 140, null);

        List<DraftChunk> chunks = chunker.chunk(List.of(
                new Block.Heading(1, "长段", 1, false),
                new Block.Paragraph(longText, 1)), options);

        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(chunks).anySatisfy(chunk -> assertThat(chunk.hasWarning()).isTrue());
    }

    @Test
    @DisplayName("没有标题时只按长度切，headingPath 为空")
    void worksWithoutHeadings() {
        List<DraftChunk> chunks = chunker.chunk(List.of(
                new Block.Paragraph("第一段。", 1),
                new Block.Paragraph("第二段。", 1)));

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).headingPath()).isEmpty();
        assertThat(chunks.get(0).content()).isEqualTo("第一段。 第二段。");
    }
}
