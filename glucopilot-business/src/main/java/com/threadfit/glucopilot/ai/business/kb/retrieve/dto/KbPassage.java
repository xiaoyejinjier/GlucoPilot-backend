package com.threadfit.glucopilot.ai.business.kb.retrieve.dto;

/**
 * 一条检索命中（已经过回源校验、可以给模型看的形态）。
 *
 * @param docId           文档 id
 * @param docVersion      命中的版本号
 * @param chunkId         命中块 id（{@code kb_chunk.id}，引用与排查都用它）
 * @param title           文档标题
 * @param category        MEDICAL / PRODUCT
 * @param appVersionLabel 适用版本标签（说明性资料才有，医学文档通常为 null）
 * @param headingPath     面包屑（形如「二甲双胍用药说明 &gt; 用法与剂量」）
 * @param text            正文（已截断，见 {@code truncated}）
 * @param score           融合分（RRF，只用于排序，跨查询不可比）
 * @param truncated       正文是否被截断
 */
public record KbPassage(long docId,
                        Integer docVersion,
                        long chunkId,
                        String title,
                        String category,
                        String appVersionLabel,
                        String headingPath,
                        String text,
                        double score,
                        boolean truncated) {

    /**
     * 给模型看的「出处」行：标题 + 小节 +（若有）版本。
     *
     * <p>版本放在这里而不是每轮可见的系统提示里：系统提示一旦带可变内容，
     * 前缀缓存就从 90% 命中掉到 20% 那一档。</p>
     */
    public String citation() {
        StringBuilder sb = new StringBuilder("《").append(title == null ? "未命名文档" : title).append("》");
        if (headingPath != null && !headingPath.isBlank() && !headingPath.equals(title)) {
            sb.append(' ').append(headingPath);
        }
        if (appVersionLabel != null && !appVersionLabel.isBlank()) {
            sb.append("（").append(appVersionLabel.trim()).append("）");
        }
        return sb.toString();
    }
}
