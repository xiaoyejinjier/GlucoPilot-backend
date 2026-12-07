package com.threadfit.glucopilot.ai.business.kb.chunk;

import com.threadfit.glucopilot.ai.business.kb.parse.Block;
import com.threadfit.glucopilot.ai.business.kb.parse.ParseWarning;
import com.threadfit.glucopilot.ai.business.kb.parse.ParsedDocument;
import com.threadfit.glucopilot.ai.business.kb.parse.TextNormalizer;
import com.threadfit.glucopilot.ai.business.kb.chunk.support.ChunkTokens;
import com.threadfit.glucopilot.ai.business.kb.chunk.support.SentenceSplitter;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 结构优先的切片实现。
 *
 * <h2>为什么先按标题分节，再在节内按目标 token 装箱</h2>
 * 参考实现（切片设计 R1）是"逐页切"，理由是"跨页后 pageNum 填哪个"——这是拿字段能力去限制切分。
 * 这里反过来：先按标题聚合"节"（一份文档的自然语义单元），节内再按句子装箱。
 * 页面信息退化为块上的 {@code pageFrom/pageTo}（一个块可以跨页），矛盾自然消失。
 *
 * <h2>标题文本为什么要前置进正文</h2>
 * 词法召回（ngram/BM25）只会命中正文里出现过的词。如果标题只存在于面包屑以外的元数据里，
 * 「格列美脲」这种只出现在小节标题里的关键词就召回不到。前置之后，标题既是召回信号，
 * 也顺带成了 embedding 的语义前缀（对短块尤其重要）。
 *
 * <h2>重叠为什么必须对齐句首</h2>
 * 重叠的作用是"上一块结尾的上下文在下一块还能看到"。从半句话开始的重叠既读不通，
 * 也会让下一块的开头出现「。格列美脲」这类残句——embedding 会把残句当成正文的一部分。
 */
@Component
    /**
     * <p>按「节」切片：先用 Heading 序列把块聚成一个个小节，再在节内按句装箱成块。</p>
     * <p>选按节而不是按固定字数，是因为检索命中后要回填面包屑（{@code 文档 > 小节}）；
     * 跨节切出来的块会把两个不相干的小节塞进同一段，面包屑就失去意义。
     * 节内再按句切并做尾部对齐、重叠对齐句首，是为了让句子不被切断。</p>
     */
public class SectionChunker implements Chunker {

    /** 面包屑最多保留几层（更深的不进正文，避免前缀吃掉太多 token）。 */
    private static final int MAX_HEADING_DEPTH = 3;

    /** 相邻层级的连接符。 */
    private static final String PATH_SEPARATOR = " > ";

    @Override
    /** {@inheritDoc} */
    /**
     * 实现细节（接口约定见 {@link Chunker#chunk}）：
     * <ul>
     *   <li>重叠量按 token 回退后<b>再对齐到句首</b>，否则上一块的尾巴会以半句形式重复出现；</li>
     *   <li>末块小于 {@code minTokens} 时并入前一块，避免出现"只有一句话"的碎块；</li>
     *   <li>{@code content} 前缀写入 {@code headingPath}，且前缀 token 计入预算——召回与引用都靠它。</li>
     * </ul>
     * @param blocks 块序列（解析结果，按文档顺序，不修改入参）
     * @param options 切片参数（目标/上限/重叠/最小/字符硬闸），为空时用默认值
     */
    public List<DraftChunk> chunk(List<Block> blocks, ChunkOptions options) {
        if (blocks == null || blocks.isEmpty() || options == null) {
            return List.of();
        }
        List<Raw> raws = new ArrayList<>();
        Deque<HeadingRef> headings = new ArrayDeque<>();
        List<SectionBlock> bucket = new ArrayList<>();

        for (int i = 0; i < blocks.size(); i++) {
            Block block = blocks.get(i);
            if (block instanceof Block.Heading heading) {
                flushSection(raws, bucket, headings, options);
                bucket.clear();
                while (!headings.isEmpty() && headings.peekLast().level() >= heading.level()) {
                    headings.removeLast();
                }
                if (headings.size() >= MAX_HEADING_DEPTH) {
                    headings.removeFirst();
                }
                headings.addLast(new HeadingRef(heading.level(), heading.text()));
                continue;
            }
            if (block instanceof Block.PageBreak) {
                // 页信息已经在每个块上（pageNum）；分页标记本身不产出内容
                continue;
            }
            if (block instanceof Block.Table table) {
                flushSection(raws, bucket, headings, options);
                bucket.clear();
                raws.addAll(tableChunks(table, headings, options, i));
                continue;
            }
            if (block instanceof Block.Code code) {
                flushSection(raws, bucket, headings, options);
                bucket.clear();
                raws.addAll(codeChunks(code, headings, options, i));
                continue;
            }
            bucket.add(new SectionBlock(i, block));
        }
        flushSection(raws, bucket, headings, options);
        return toDrafts(raws, options);
    }

    /**
     * 便捷入口：解析结果直接切片，并把解析阶段的警告折算成"没有标题"的提示。
     * @param document 解析结果（块序列 + 统计 + 警告）
     * @param options 切片参数（目标/上限/重叠/最小/字符硬闸），为空时用默认值
     */
    public List<DraftChunk> chunk(ParsedDocument document, ChunkOptions options) {
        if (document == null) {
            return List.of();
        }
        List<DraftChunk> chunks = chunk(document.blocks(), options);
        if (chunks.isEmpty() && document.hasWarning(ParseWarning.Code.NO_HEADINGS)) {
            return List.of();
        }
        return chunks;
    }

    // ------------------------------------------------------------------ 正文

    private void flushSection(List<Raw> raws, List<SectionBlock> bucket, Deque<HeadingRef> headings,
                              ChunkOptions options) {
        if (bucket.isEmpty()) {
            return;
        }
        List<Unit> units = toUnits(bucket);
        String headingPath = pathOf(headings);
        int headingLevel = headings.isEmpty() ? 0 : headings.peekLast().level();

        List<Raw> local = new ArrayList<>();
        int i = 0;
        while (i < units.size()) {
            int start = i;
            int pageFrom = units.get(start).pageNum;
            int pageTo = pageFrom;
            int blockFrom = units.get(start).blockIndex;
            int blockTo = blockFrom;
            StringBuilder body = new StringBuilder();
            int tokens = 0;
            while (i < units.size()) {
                Unit unit = units.get(i);
                int unitTokens = ChunkTokens.estimate(unit.text);
                if (tokens > 0 && tokens + unitTokens > options.targetTokens()) {
                    break;
                }
                if (body.length() > 0) {
                    body.append(' ');
                }
                body.append(unit.text);
                tokens += unitTokens;
                pageFrom = Math.min(pageFrom, unit.pageNum);
                pageTo = Math.max(pageTo, unit.pageNum);
                blockFrom = Math.min(blockFrom, unit.blockIndex);
                blockTo = Math.max(blockTo, unit.blockIndex);
                i++;
                if (tokens >= options.targetTokens()) {
                    break;
                }
            }
            if (body.length() == 0) {
                // 理论上不会发生（内层至少会吃下一个单元）；防御性前进，避免死循环
                i++;
                continue;
            }
            local.add(new Raw(headingPath, headingLevel, body.toString(), pageFrom, pageTo,
                    blockFrom, blockTo, Strategy.SECTION, null));

            if (i < units.size()) {
                int overlapCap = Math.min(options.overlapTokens(), tokens / 2);
                int back = i;
                int acc = 0;
                for (int j = i - 1; j > start; j--) {
                    int t = ChunkTokens.estimate(units.get(j).text);
                    if (acc + t > overlapCap) {
                        break;
                    }
                    acc += t;
                    back = j;
                }
                // 至少前进一个单元：否则同一段会被无限重复（重叠是"回头看一点"，不是"原地踏步"）
                i = Math.max(back, start + 1);
            }
        }
        mergeShortTail(local, options);
        raws.addAll(local);
    }

    /** 尾部过短的块并入前一块（仍受 maxTokens 约束）。 */
    private void mergeShortTail(List<Raw> local, ChunkOptions options) {
        if (local.size() < 2) {
            return;
        }
        Raw last = local.get(local.size() - 1);
        Raw previous = local.get(local.size() - 2);
        if (ChunkTokens.estimate(last.body) >= options.minTokens()) {
            return;
        }
        int merged = ChunkTokens.estimate(previous.body + " " + last.body);
        if (merged > options.maxTokens()) {
            return;
        }
        local.set(local.size() - 2, new Raw(previous.headingPath, previous.headingLevel,
                previous.body + " " + last.body,
                Math.min(previous.pageFrom, last.pageFrom), Math.max(previous.pageTo, last.pageTo),
                Math.min(previous.blockFrom, last.blockFrom), Math.max(previous.blockTo, last.blockTo),
                previous.strategy, previous.warning));
        local.remove(local.size() - 1);
    }

    /** 段落 → 句子单元（列表项的缩进只加在第一句上，避免每句都缩进）。 */
    private List<Unit> toUnits(List<SectionBlock> bucket) {
        List<Unit> units = new ArrayList<>();
        for (SectionBlock sectionBlock : bucket) {
            Block block = sectionBlock.block;
            String text = Block.textOf(block);
            if (text.isBlank()) {
                continue;
            }
            String indent = block instanceof Block.Paragraph paragraph ? paragraph.indent() : "";
            List<String> sentences = SentenceSplitter.split(text);
            boolean first = true;
            for (String sentence : sentences) {
                String unitText = first && !indent.isEmpty() ? indent + sentence : sentence;
                first = false;
                units.add(new Unit(unitText, block.pageNum(), sectionBlock.index));
            }
        }
        return units;
    }

    // ------------------------------------------------------------------ 表格

    private List<Raw> tableChunks(Block.Table table, Deque<HeadingRef> headings, ChunkOptions options,
                                  int blockIndex) {
        String headingPath = pathOf(headings);
        int headingLevel = headings.isEmpty() ? 0 : headings.peekLast().level();
        String rendered = table.render();
        if (rendered.isBlank()) {
            return List.of();
        }
        if (ChunkTokens.estimate(rendered) <= options.maxTokens()) {
            return List.of(new Raw(headingPath, headingLevel, rendered, table.pageNum(), table.pageNum(),
                    blockIndex, blockIndex, Strategy.TABLE, null));
        }

        // 超限：表头 + 每 N 行，并在每块末尾标注「（续 k/n）」，让读者知道这不是完整表
        String headerLine = table.header().isEmpty() ? "" : String.join(" | ", table.header());
        List<List<String>> groups = new ArrayList<>();
        List<String> current = new ArrayList<>();
        int headerTokens = ChunkTokens.estimate(headerLine);
        int tokens = headerTokens;
        for (List<String> row : table.rows()) {
            String line = String.join(" | ", row);
            int lineTokens = ChunkTokens.estimate(line);
            if (!current.isEmpty() && tokens + lineTokens > options.maxTokens()) {
                groups.add(current);
                current = new ArrayList<>();
                tokens = headerTokens;
            }
            current.add(line);
            tokens += lineTokens;
        }
        if (!current.isEmpty()) {
            groups.add(current);
        }
        List<Raw> raws = new ArrayList<>(groups.size());
        for (int g = 0; g < groups.size(); g++) {
            StringBuilder body = new StringBuilder();
            if (!table.caption().isEmpty()) {
                body.append(table.caption()).append('\n');
            }
            if (!headerLine.isEmpty()) {
                body.append(headerLine).append('\n');
            }
            body.append(String.join("\n", groups.get(g)));
            body.append("（续 ").append(g + 1).append('/').append(groups.size()).append("）");
            raws.add(new Raw(headingPath, headingLevel, body.toString(), table.pageNum(), table.pageNum(),
                    blockIndex, blockIndex, Strategy.TABLE, null));
        }
        return raws;
    }

    // ------------------------------------------------------------------ 代码

    private List<Raw> codeChunks(Block.Code code, Deque<HeadingRef> headings, ChunkOptions options,
                                 int blockIndex) {
        String headingPath = pathOf(headings);
        int headingLevel = headings.isEmpty() ? 0 : headings.peekLast().level();
        String text = code.text();
        if (text.isBlank()) {
            return List.of();
        }
        if (ChunkTokens.estimate(text) <= options.maxTokens()) {
            return List.of(new Raw(headingPath, headingLevel, text, code.pageNum(), code.pageNum(),
                    blockIndex, blockIndex, Strategy.CODE, null));
        }
        List<Raw> raws = new ArrayList<>();
        StringBuilder body = new StringBuilder();
        int tokens = 0;
        for (String line : text.split("\n", -1)) {
            int lineTokens = ChunkTokens.estimate(line) + 1;
            if (body.length() > 0 && tokens + lineTokens > options.maxTokens()) {
                raws.add(new Raw(headingPath, headingLevel, body.toString(), code.pageNum(), code.pageNum(),
                        blockIndex, blockIndex, Strategy.CODE, null));
                body.setLength(0);
                tokens = 0;
            }
            body.append(line).append('\n');
            tokens += lineTokens;
        }
        if (body.length() > 0) {
            raws.add(new Raw(headingPath, headingLevel, body.toString().stripTrailing(), code.pageNum(),
                    code.pageNum(), blockIndex, blockIndex, Strategy.CODE, null));
        }
        return raws;
    }

    // ------------------------------------------------------------------ 收尾

    /** 把中间结果变成 {@link DraftChunk}：补面包屑、算 hash、套字符硬闸。 */
    private List<DraftChunk> toDrafts(List<Raw> raws, ChunkOptions options) {
        List<DraftChunk> drafts = new ArrayList<>(raws.size());
        int index = 0;
        for (Raw raw : raws) {
            String body = raw.body.strip();
            if (body.isEmpty()) {
                continue;
            }
            String prefix = raw.headingPath.isEmpty() ? "" : raw.headingPath + "\n";
            // 面包屑也占 token，所以字符闸要减掉它
            int budget = Math.max(64, options.maxChars() - prefix.length());
            String warning = raw.warning;
            if (prefix.length() + body.length() > options.maxChars()) {
                String remaining = body;
                int part = 1;
                while (prefix.length() + remaining.length() > options.maxChars()) {
                    int cut = SentenceSplitter.cutIndex(remaining, budget);
                    String piece = remaining.substring(0, cut).strip();
                    remaining = remaining.substring(cut).strip();
                    if (!piece.isEmpty()) {
                        drafts.add(build(index++, raw, prefix, piece,
                                warning != null ? warning : "超过字符上限，" + part + " 段硬切"));
                    }
                    part++;
                    if (remaining.isEmpty()) {
                        break;
                    }
                }
                if (!remaining.isEmpty()) {
                    drafts.add(build(index++, raw, prefix, remaining, warning));
                }
                continue;
            }
            drafts.add(build(index++, raw, prefix, body, warning));
        }
        return drafts;
    }

    private DraftChunk build(int index, Raw raw, String prefix, String body, String warning) {
        String normalizedBody = TextNormalizer.normalize(body);
        String content = prefix.isEmpty() ? normalizedBody : prefix + normalizedBody;
        String hash = hashOf(raw.headingPath, normalizedBody);
        return new DraftChunk(index, raw.headingPath, raw.headingLevel, raw.blockFrom, raw.blockTo,
                raw.pageFrom > 0 ? raw.pageFrom : null, raw.pageTo > 0 ? raw.pageTo : null,
                content, hash, ChunkTokens.estimate(content), TextNormalizer.charCount(normalizedBody),
                raw.strategy, warning);
    }

    /** hash 只认「面包屑 + 正文」，不含 chunkIndex 与页码：改版后位置变了但内容没变时仍可复用。 */
    private String hashOf(String headingPath, String body) {
        return ParsedDocument.sha256(TextNormalizer.VERSION + "|" + headingPath + "|" + body);
    }

    private String pathOf(Deque<HeadingRef> headings) {
        if (headings.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>(headings.size());
        for (HeadingRef heading : headings) {
            if (!heading.text.isBlank()) {
                parts.add(heading.text);
            }
        }
        return String.join(PATH_SEPARATOR, parts);
    }

    // ------------------------------------------------------------------ 内部类型

    private record HeadingRef(int level, String text) {
    }

    private record SectionBlock(int index, Block block) {
    }

    private record Unit(String text, int pageNum, int blockIndex) {
    }

    /** 中间形态：还没算 hash、可能还要被合并或硬切。 */
    private record Raw(String headingPath, int headingLevel, String body, int pageFrom, int pageTo,
                       int blockFrom, int blockTo, Strategy strategy, String warning) {
    }
}
