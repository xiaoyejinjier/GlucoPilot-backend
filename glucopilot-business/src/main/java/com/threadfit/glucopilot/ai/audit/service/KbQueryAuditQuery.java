package com.threadfit.glucopilot.ai.audit.service;

import com.threadfit.glucopilot.ai.audit.dto.AiAuditDtos;
import com.threadfit.glucopilot.common.api.PageQuery;
import com.threadfit.glucopilot.common.api.PageResult;

/**
 * 知识库检索审计的只读端口（{@code kb_query_log}）。
 *
 * <h2>为什么做成端口而不是塞进 {@code AiAuditService}</h2>
 * 与审核命中、翻译缓存同一个理由：<b>谁的表谁写 SQL</b>。这张表属于知识库域
 * （写入方是 {@code KbQueryRecorder}），但对外契约归 ai 审计——路径、权限、行结构都在
 * {@code ai.audit} 包里，实现由 {@code kb.query} 提供。这样 URL 只有一套，
 * 同时不会让 {@code AiAuditService} 越长越大。
 */
public interface KbQueryAuditQuery {

    /**
     * 分页查询检索审计。
     *
     * @param userId 只看某个人的检索；为空不过滤
     * @param hit    {@code true} 只看命中、{@code false} 只看未命中、{@code null} 全部
     */
    PageResult<AiAuditDtos.KbQueryRow> page(Long userId, Boolean hit, PageQuery query);
}
