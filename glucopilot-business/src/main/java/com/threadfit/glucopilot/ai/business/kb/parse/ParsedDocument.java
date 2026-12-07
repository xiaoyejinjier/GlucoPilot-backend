package com.threadfit.glucopilot.ai.business.kb.parse;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/**
 * 解析结果。
 *
 * @param title    文档标题（优先取文档内声明，取不到再回退文件名）
 * @param format   实际判定的格式（可能由 magic 纠正过扩展名）
 * @param blocks   结构块序列
 * @param stats    统计
 * @param warnings 非致命问题
 */
public record ParsedDocument(
        String title,
        DocumentFormat format,
        List<Block> blocks,
        ParseStats stats,
        List<ParseWarning> warnings) {

    public ParsedDocument {
        if (title == null) {
            title = "";
        }
        format = format == null ? DocumentFormat.TXT : format;
        blocks = blocks == null ? List.of() : List.copyOf(blocks);
        stats = stats == null ? ParseStats.simple(0, 0, 0, null) : stats;
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }

    /**
     * 纯文本视图：块之间按块类型给出分隔——标题独占一行、表格用 Markdown 管道符、
     * 分页标记不输出字符（只让相邻段落不粘连）。
     *
     * <p>用 {@link StringBuilder} 而不是 {@code stream().reduce()}：后者在 JDK 里的实现是
     * "每次 f(a,b) 都可能复制一遍字符串"，几千个块就是 O(n²) 的拷贝。</p>
     */
    public String plainText() {
        StringBuilder sb = new StringBuilder(Math.max(64, stats.chars() + 32));
        for (Block block : blocks) {
            switch (block) {
                case Block.Heading h -> sb.append(h.text()).append('\n');
                case Block.Paragraph p -> sb.append(p.indent()).append(p.text()).append('\n');
                case Block.Table t -> sb.append(t.render()).append('\n');
                case Block.Code c -> sb.append(c.text()).append('\n');
                case Block.ImageRef i -> {
                    if (!i.alt().isEmpty()) {
                        sb.append(i.alt()).append('\n');
                    }
                }
                case Block.PageBreak ignored -> sb.append('\n');
            }
        }
        return TextNormalizer.normalize(sb.toString());
    }

    /**
     * 内容指纹。带上 {@link TextNormalizer#VERSION}：规范化规则一变，所有文档的 hash 都会变，
     * 这正是"需要重建索引"的信号，而不是意外。
     */
    public String contentHash() {
        return sha256(TextNormalizer.VERSION + "|" + plainText());
    }

    /**
     * 某类警告的条数（报表/测试用）。
     * @param code 错误码或业务编码（按方法说明）
     */
    public long warningCount(ParseWarning.Code code) {
        return warnings.stream().filter(w -> w.code() == code).count();
    }

    /**
     * 是否含有某一类警告。
     * @param code 警告类型
     * @return 至少有一条该类型警告时为 true
     * @param code 错误码或业务编码（按方法说明）
     */
    public boolean hasWarning(ParseWarning.Code code) {
        return warningCount(code) > 0;
    }

    /** 标题块数量（来自 blocks，而不是 stats——测试要能交叉校验）。 */
    public int headingCount() {
        return (int) blocks.stream().filter(b -> b instanceof Block.Heading).count();
    }

    /**
     * 计算一段文本的 sha256（十六进制小写）。用于内容指纹与 {@code kb_chunk.content_hash}。
     * @param text 待处理文本（已规范化或待规范化，按方法说明）
     */
    public static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            // JDK 必然提供 SHA-256；走到这里说明运行环境被裁剪过
            throw new IllegalStateException("当前 JVM 不支持 SHA-256", e);
        }
    }
}
