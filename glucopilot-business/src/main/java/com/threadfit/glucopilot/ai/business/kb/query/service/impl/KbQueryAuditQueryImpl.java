package com.threadfit.glucopilot.ai.business.kb.query.service.impl;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

import com.threadfit.glucopilot.ai.audit.dto.AiAuditDtos;
import com.threadfit.glucopilot.ai.audit.service.KbQueryAuditQuery;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbQueryLog;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbQueryLogMapper;
import com.threadfit.glucopilot.common.api.PageQuery;
import com.threadfit.glucopilot.common.api.PageResult;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * {@link KbQueryAuditQuery} 的实现：读自己的表，转成 ai 审计约定的行结构。
 *
 * <p>刻意不返回 JSON 原文片段之外的任何东西：{@code fusedIds}/{@code selectedIds} 以字符串透出，
 * 由前端自己解析——后端替它"展开成 join 后的对象"会引入 N 次额外查询，
 * 而这些数据只在排查某一次检索时才被看。
 */
@Component
@RequiredArgsConstructor
    /**
     * <p>给管理端「AI 审计 · 检索页签」用的只读查询实现。</p>
     * <p>它在 kb 模块里，实现的是 ai 模块声明的端口（{@code KbQueryAuditQuery}），
     * 这样审计页不需要知道 {@code kb_query_log} 的表结构，kb 也不需要依赖审计页。</p>
     */
public class KbQueryAuditQueryImpl implements KbQueryAuditQuery {

    private final KbQueryLogMapper queryLogMapper;

    @Override
    /**
     * {@inheritDoc}
     * @param userId 用户 ID（`user_account.id`）
     * @param hit 单条命中（块 + 分数 + 出处）
     * @param query 检索问句或 SQL 条件（按方法说明）
     */
    public PageResult<AiAuditDtos.KbQueryRow> page(Long userId, Boolean hit, PageQuery query) {
        Integer hitFlag = hit == null ? null : (hit ? 1 : 0);
        IPage<KbQueryLog> page = queryLogMapper.selectAuditPage(
                new Page<>(query.getPageNum(), query.getPageSize()), userId, hitFlag);
        List<AiAuditDtos.KbQueryRow> rows = new ArrayList<>(page.getRecords().size());
        for (KbQueryLog row : page.getRecords()) {
            rows.add(new AiAuditDtos.KbQueryRow(
                    row.getId() == null ? 0L : row.getId(),
                    row.getUserId(),
                    row.getSessionId(),
                    row.getMessageId(),
                    row.getRawQuery(),
                    row.getRewrittenQuery(),
                    row.getCategory(),
                    value(row.getLexicalHits()),
                    value(row.getVectorHits()),
                    row.getFusedIds(),
                    row.getSelectedIds(),
                    row.getTopScore() == null ? null : row.getTopScore().doubleValue(),
                    row.getDegraded(),
                    row.getHit() != null && row.getHit() == 1,
                    row.getLatencyMs(),
                    value(row.getDroppedLowScore()),
                    row.getGmtCreate()));
        }
        return PageResult.of(query.getPageNum(), query.getPageSize(), page.getTotal(), rows);
    }

    private static int value(Integer number) {
        return number == null ? 0 : number;
    }
}
