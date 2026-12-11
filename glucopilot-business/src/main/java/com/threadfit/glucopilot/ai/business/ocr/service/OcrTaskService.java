package com.threadfit.glucopilot.ai.business.ocr.service;

import com.threadfit.glucopilot.ai.business.ocr.dto.OcrDtos;

/**
 * 血糖仪读数识别任务契约（接口 2.21 / 2.22）。
 *
 * <h2>为什么是"任务"而不是同步接口</h2>
 * 视觉识别既慢又贵：创建任务立刻返回 taskId，识别在后台线程池里跑，客户端轮询详情。
 * 这样超时/重试都不会重复扣费——幂等靠调用方带的 Idempotency-Key（有快照键时直接复用结果）。
 *
 * <h2>归属强校验</h2>
 * 必须校验 mediaId 属于当前用户且业务类型匹配：缺了这一步，用户 A 可以传 B 的 mediaId，
 * 服务端会把 B 的图片读出来识别给 A 看——那是实质性的越权内容泄露。
 */
public interface OcrTaskService {

    /** 2.21 创建识别任务（幂等键存在时复用既有结果）。 */
    OcrDtos.TaskView create(OcrDtos.CreateRequest request, Long userId);

    /**
     * 同步执行一次识别（任务队列与本地线程池共用）。
     *
     * <p>先用条件更新把任务从 {@code PENDING} 抢成 {@code RUNNING}：抢不到说明已经有人在跑
     * （或已经出了结果），直接返回。这样重复投递的消息不会二次调用视觉模型。
     */
    void recognizeNow(Long taskId, Long userId);
    /** 2.22 查询任务详情（只能查自己的）。 */
    OcrDtos.TaskView detail(Long id, Long userId);

    /**
     * 把识别出的血糖值确认入库（2.23）。
     *
     * <p>语义是「用户看过识别结果，说『对，就记这个数』」：服务端用任务行上的
     * {@code media_id} 与固定的 {@code sourceType=OCR} 落库，客户端不需要（也不应该）自己拼来源，
     * 否则「这条血糖来自哪张照片」的溯源会在客户端漏传时静默断掉。</p>
     *
     * @return 与 {@code PUT /glucose-records/by-node} 相同的 UpsertResult（同一节点当天覆盖、不新增行）
     */
    com.threadfit.glucopilot.glucose.dto.GlucoseDtos.UpsertResult apply(
            Long id, OcrDtos.ApplyRequest request, Long userId);

    /**
     * 账号注销：物理删除该用户的识别任务记录。
     * <p>识别结果含血糖读数，属敏感健康数据，注销后不留行。
     */
    void purgeAccountData(Long userId);
}