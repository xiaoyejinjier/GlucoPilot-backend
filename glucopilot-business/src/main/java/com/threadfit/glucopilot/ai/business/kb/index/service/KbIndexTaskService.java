package com.threadfit.glucopilot.ai.business.kb.index.service;

import com.threadfit.glucopilot.ai.business.kb.index.dto.KbIndexTaskView;

import java.util.List;

/**
 * 索引任务的运营面：查历史、手工重建。
 *
 * <h2>为什么和 {@link KbIndexPipelineService} 分成两个接口</h2>
 * 管道回答"怎么把一个任务执行完"，本接口回答"任务从哪来、现在什么状态"。
 * 混在一起会让管道的测试不得不准备 doc/version 两张表的夹具，而管道本身只需要一个 taskId。
 *
 * <h2>为什么重试一定是"新建一行"</h2>
 * 复用旧行意味着覆盖 {@code error_code}/{@code attempt}，下一次再出问题时，
 * 就再也答不出"上一次是什么失败、试了几次"。历史的价值高于少一行数据。
 */
public interface KbIndexTaskService {

    /** 管理端最多一次取多少条任务历史（再多也没有人看）。 */
    int MAX_TASKS = 50;

    /**
     * 对已发布的版本重建索引：新建一条 {@code REINDEX} 任务并尝试立刻派发。
     *
     * <p>只允许 {@code PUBLISHED}：{@code DRAFT} 预跑会把未审内容写进向量库，等于绕过审核；
     * 想"看效果"应该用切片预览（它不落库、不进向量库）。</p>
     *
     * @return 新任务 id
     * @throws com.threadfit.glucopilot.common.exception.BizException 文档/版本不存在（404）、
     *         状态不是 PUBLISHED（409）、没有解析产物（422）
     */
    long reindex(Long docId, Integer docVersion, Long operatorId);

    /** 某篇文档的任务历史，新的在前。 */
    List<KbIndexTaskView> recentTasks(Long docId, int limit);
}
