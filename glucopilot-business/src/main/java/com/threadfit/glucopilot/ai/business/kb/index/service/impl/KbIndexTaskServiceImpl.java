package com.threadfit.glucopilot.ai.business.kb.index.service.impl;

import com.threadfit.glucopilot.ai.business.kb.data.entity.KbDoc;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbDocVersion;
import com.threadfit.glucopilot.ai.business.kb.data.entity.KbIndexTask;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbDocMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbDocVersionMapper;
import com.threadfit.glucopilot.ai.business.kb.data.mapper.KbIndexTaskMapper;
import com.threadfit.glucopilot.ai.business.kb.index.dto.KbIndexTaskView;
import com.threadfit.glucopilot.ai.business.kb.index.mq.KbIndexJobs;
import com.threadfit.glucopilot.ai.business.kb.index.service.KbIndexTaskService;
import com.threadfit.glucopilot.ai.config.properties.AiKbProperties;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.audit.OpsAuditRecorder;
import com.threadfit.glucopilot.common.exception.BizException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;

import lombok.RequiredArgsConstructor;

/**
 * 索引任务运营面的实现。
 *
 * <h2>三个校验的顺序是有意的</h2>
 * 先"文档在不在"（404）→ 再"版本在不在"（404）→ 再"状态对不对"（409）→ 最后"有没有解析产物"（422）。
 * 顺序反了会把"文档根本没有这个版本"说成"状态不对"，运营照着改状态永远改不对。
 */
@Component
@RequiredArgsConstructor
    /**
     * <p>索引任务的运营面：重建索引（新建任务行并投递）与任务历史查询。</p>
     */
public class KbIndexTaskServiceImpl implements KbIndexTaskService {

    private static final Logger LOG = LoggerFactory.getLogger(KbIndexTaskServiceImpl.class);

    private static final String PUBLISHED = "PUBLISHED";

    private static final String TASK_REINDEX = "REINDEX";

    private static final String STATUS_PENDING = "PENDING";

    private final KbDocMapper docMapper;

    private final KbDocVersionMapper versionMapper;

    private final KbIndexTaskMapper taskMapper;

    private final KbIndexJobs indexJobs;

    private final AiKbProperties properties;

    private final OpsAuditRecorder audit;

    @Override
    /**
     * {@inheritDoc}
     * @param docId 文档 ID（`kb_doc.id`）
     * @param docVersion 文档版本号（`kb_doc_version.doc_version`，从 1 起）
     * @param operatorId 当前操作人（RuoYi `user_id`；服务层显式传入，不读 ThreadLocal）
     */
    public long reindex(Long docId, Integer docVersion, Long operatorId) {
        KbDoc doc = docId == null ? null : docMapper.selectById(docId);
        if (doc == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "知识库文档不存在");
        }
        KbDocVersion version = docVersion == null ? null : versionMapper.selectFull(docId, docVersion);
        if (version == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "文档版本不存在：v" + docVersion);
        }
        if (!PUBLISHED.equals(version.getReviewState())) {
            throw new BizException(ErrorCode.CONFLICT,
                    "只有已发布的版本可以重建索引（当前 " + version.getReviewState()
                            + "）：草稿预跑会把未审内容写进向量库，等于绕过审核；看效果请用切片预览");
        }
        if (version.getParsedRevision() == null || !StringUtils.hasText(version.getBlocksJson())) {
            throw new BizException(ErrorCode.UNPROCESSABLE, "这一版没有解析产物，无法重建索引：请先重新解析");
        }

        KbIndexTask task = new KbIndexTask();
        task.setDocId(docId);
        task.setDocVersion(docVersion);
        task.setParsedRevision(version.getParsedRevision());
        task.setTaskType(TASK_REINDEX);
        task.setStatus(STATUS_PENDING);
        task.setAttempt(0);
        task.setMaxAttempt(properties.getIndex().getMaxAttempt());
        task.setCreatedBy(operatorId);
        taskMapper.insert(task);

        // 派发失败不算失败：任务行已经在待办里，补扫会在 5 分钟内捡起来。
        boolean dispatched = indexJobs.publish(task.getId(), docId, docVersion, "manual");
        LOG.info("手工重建索引 docId={} version={} taskId={} parsedRevision={} dispatched={}",
                docId, docVersion, task.getId(), version.getParsedRevision(), dispatched);
        audit.record("kb", "kb_doc_reindex", "重建知识库索引", "kb_doc", docId,
                "{\"docVersion\":" + docVersion + ",\"taskId\":" + task.getId()
                        + ",\"dispatched\":" + dispatched + "}");
        return task.getId();
    }

    @Override
    /**
     * {@inheritDoc}
     * @param docId 文档 ID（`kb_doc.id`）
     * @param limit 返回条数上限（调用方需保证已夹取到合法区间）
     */
    public List<KbIndexTaskView> recentTasks(Long docId, int limit) {
        // 未知文档返回 404 而不是空数组：前端拿到空数组会以为"这篇文档从没索引过"，
        // 而实际可能是 docId 传错（或者文档已被物理清理），两者该给不同提示。
        if (docId == null || docMapper.selectById(docId) == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "知识库文档不存在");
        }
        int safeLimit = Math.max(1, Math.min(limit <= 0 ? MAX_TASKS : limit, MAX_TASKS));
        return taskMapper.selectByDoc(docId, safeLimit).stream().map(KbIndexTaskServiceImpl::toView).toList();
    }

    private static KbIndexTaskView toView(KbIndexTask task) {
        return new KbIndexTaskView(task.getId(),
                task.getDocVersion() == null ? 0 : task.getDocVersion(),
                task.getTaskType(),
                task.getStatus(),
                task.getAttempt(),
                task.getMaxAttempt(),
                task.getErrorCode(),
                task.getErrorMsg(),
                task.getStartedAt(),
                task.getFinishedAt(),
                task.getGmtCreate());
    }
}
