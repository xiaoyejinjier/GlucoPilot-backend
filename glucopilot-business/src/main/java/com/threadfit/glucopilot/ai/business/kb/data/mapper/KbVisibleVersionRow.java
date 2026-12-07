package com.threadfit.glucopilot.ai.business.kb.data.mapper;

import lombok.Data;

/** 当前可检索的（文档, 版本）一行：回源校验的产物，带标题与类别。 */
@Data
    /**
     * <p>回源校验的结果行：某个版本"是否对外可见"以及它的类目与标题。</p>
     * <p>检索拿到向量命中后，必须回 MySQL 用这张表复核一次——PG 里只有向量，
     * 不判断文档是否已下架、是否过了有效期。这就是"治理在 MySQL、检索在 PG"
     * 不需要分布式事务的原因：PG 只是索引副本，真相在 MySQL。</p>
     */
public class KbVisibleVersionRow {

    private Long docId;

    private Integer docVersion;

    private String category;

    private String title;

    /** 说明书/资料的适用版本标签（{@code kb_doc_version.app_version_label}），医学文档通常为空。 */
    private String appVersionLabel;
}
