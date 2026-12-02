package com.threadfit.glucopilot.ai.business.kb.data.mapper;

import lombok.Data;

/** 当前可检索的（文档, 版本）一行：回源校验的产物，带标题与类别。 */
@Data
public class KbVisibleVersionRow {

    private Long docId;

    private Integer docVersion;

    private String category;

    private String title;
}
