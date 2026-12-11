package com.threadfit.glucopilot.ai.business.ocr.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.threadfit.glucopilot.ai.business.ocr.dto.OcrDtos.ApplyRequest;
import com.threadfit.glucopilot.ai.business.ocr.dto.OcrDtos.CreateRequest;
import com.threadfit.glucopilot.ai.business.ocr.dto.OcrDtos.GlucoseResult;
import com.threadfit.glucopilot.ai.business.ocr.dto.OcrDtos.TaskView;
import com.threadfit.glucopilot.ai.business.ocr.entity.OcrTask;
import com.threadfit.glucopilot.ai.business.ocr.mapper.OcrTaskMapper;
import com.threadfit.glucopilot.ai.scene.SceneCode;
import com.threadfit.glucopilot.ai.vision.VisionAnalyzer;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.context.RequestContext;
import com.threadfit.glucopilot.common.enums.CodeEnum;
import com.threadfit.glucopilot.common.enums.CodeEnum.MediaBizType;
import com.threadfit.glucopilot.common.enums.CodeEnum.OcrBizType;
import com.threadfit.glucopilot.common.enums.CodeEnum.TaskStatus;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.common.idempotency.IdempotencyStore;
import com.threadfit.glucopilot.common.util.JsonUtils;
import com.threadfit.glucopilot.file.entity.MediaFile;
import com.threadfit.glucopilot.file.service.MediaFileService;
import com.threadfit.glucopilot.glucose.dto.GlucoseDtos;
import com.threadfit.glucopilot.glucose.record.service.GlucoseRecordService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.concurrent.Executor;
import com.threadfit.glucopilot.ai.business.ocr.service.OcrTaskService;

@Slf4j
@Service
public class OcrTaskServiceImpl implements OcrTaskService {

    private static final String RECOGNIZE_INSTRUCTION =
            "请读取这张血糖仪照片中的血糖数值和单位，严格按系统提示词输出 JSON。";
    private static final int RAW_TEXT_MAX_LENGTH = 128;
    private static final int ERROR_MAX_LENGTH = 512;
    /** 用户没写备注时的默认值：让「这条是 OCR 识出来的」在列表里也能一眼看出。 */
    private static final String DEFAULT_APPLY_REMARK = "OCR 识别确认";

    private final OcrTaskMapper taskMapper;
    private final MediaFileService mediaFileService;
    private final VisionAnalyzer visionAnalyzer;
    private final JsonUtils jsonUtils;
    private final IdempotencyStore idempotencyStore;
    private final Executor taskExecutor;
    /** 识别结果最终要落进血糖记录表；这里直接复用血糖模块的 upsert，避免两套写入口径。 */
    private final GlucoseRecordService glucoseRecordService;
    /** 任务队列的派发口；队列没开时返回 false，这里退回本地线程池。 */
    private final com.threadfit.glucopilot.ai.business.ocr.mq.OcrTaskJobs taskJobs;

    public OcrTaskServiceImpl(OcrTaskMapper taskMapper,
                          MediaFileService mediaFileService,
                          VisionAnalyzer visionAnalyzer,
                          JsonUtils jsonUtils,
                          IdempotencyStore idempotencyStore,
                          @Qualifier("ocrTaskExecutor") Executor taskExecutor,
                          com.threadfit.glucopilot.ai.business.ocr.mq.OcrTaskJobs taskJobs,
                          GlucoseRecordService glucoseRecordService) {
        this.taskMapper = taskMapper;
        this.mediaFileService = mediaFileService;
        this.visionAnalyzer = visionAnalyzer;
        this.jsonUtils = jsonUtils;
        this.idempotencyStore = idempotencyStore;
        this.taskExecutor = taskExecutor;
        this.taskJobs = taskJobs;
        this.glucoseRecordService = glucoseRecordService;
    }

    @Override
    public TaskView create(CreateRequest request, Long userId) {
        OcrBizType bizType = CodeEnum.of(OcrBizType.class, request.getBizType());
        if (bizType != OcrBizType.GLUCOSE) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "本期仅支持血糖仪读数识别");
        }

        MediaFile media = findGlucosePhoto(request.getMediaId(), userId);

        String idempotencyKey = RequestContext.getIdempotencyKey();
        String snapshotKey = StringUtils.hasText(idempotencyKey)
                ? IdempotencyStore.key("ocr:create", userId, idempotencyKey)
                : null;
        if (snapshotKey != null) {
            IdempotencyStore.Claim claim = idempotencyStore.claim(snapshotKey);
            if (claim instanceof IdempotencyStore.Claim.Replay replay) {
                return jsonUtils.fromJson(replay.json(), TaskView.class);
            }
            if (claim instanceof IdempotencyStore.Claim.InFlight) {
                throw new BizException(ErrorCode.CONFLICT, "相同请求处理中，请稍后重试");
            }
        }

        try {
            OcrTask task = new OcrTask();
            task.setUserId(userId);
            task.setMediaId(media.getId());
            task.setBizType(bizType.getCode());
            task.setTaskStatus(TaskStatus.PENDING.getCode());
            taskMapper.insert(task);

            TaskView created = toView(task);
            if (snapshotKey != null) {
                idempotencyStore.complete(snapshotKey, created);
            }
            if (!taskJobs.publish(userId, task.getId())) {
                // 队列没开或这一刻发不出去：退回本地线程池，至少还能出结果
                taskExecutor.execute(() -> recognizeNow(task.getId(), userId));
            }
            return created;
        } catch (RuntimeException ex) {
            if (snapshotKey != null) {
                idempotencyStore.release(snapshotKey);
            }
            throw ex;
        }
    }

    @Override
    public TaskView detail(Long id, Long userId) {
        OcrTask task = taskMapper.selectOne(new LambdaQueryWrapper<OcrTask>()
                .eq(OcrTask::getId, id)
                .eq(OcrTask::getUserId, userId)
                .last("LIMIT 1"));
        if (task == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "OCR 任务不存在或不属于当前用户");
        }
        return toView(task);
    }

    @Override
    public GlucoseDtos.UpsertResult apply(Long id, ApplyRequest request, Long userId) {
        OcrTask task = taskMapper.selectOne(new LambdaQueryWrapper<OcrTask>()
                .eq(OcrTask::getId, id)
                .eq(OcrTask::getUserId, userId)
                .last("LIMIT 1"));
        if (task == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "OCR 任务不存在或不属于当前用户");
        }
        if (!Integer.valueOf(TaskStatus.SUCCEEDED.getCode()).equals(task.getTaskStatus())) {
            // 没识别完/识别失败时没有可信数值，不能让客户端拿一个"空结果"落库
            throw new BizException(ErrorCode.BIZ_REJECTED, "识别尚未完成或已失败，暂时无法入库");
        }
        GlucoseResult result = StringUtils.hasText(task.getOcrResultJson())
                ? jsonUtils.fromJson(task.getOcrResultJson(), GlucoseResult.class)
                : null;
        if (result == null || result.getSuggestedValue() == null) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "识别结果里没有可用数值，请手动输入");
        }

        GlucoseDtos.UpsertRequest upsert = new GlucoseDtos.UpsertRequest();
        upsert.setRecordDate(request.getRecordDate() == null ? LocalDate.now() : request.getRecordDate());
        upsert.setNodeCode(request.getNodeCode());
        upsert.setGlucoseValue(result.getSuggestedValue());
        // 来源与媒体由服务端补齐：客户端无从得知（也不应伪造）这两列
        upsert.setSourceType(CodeEnum.GlucoseSourceType.OCR.getCode());
        upsert.setMediaId(task.getMediaId());
        upsert.setRemark(StringUtils.hasText(request.getRemark()) ? request.getRemark() : DEFAULT_APPLY_REMARK);
        return glucoseRecordService.upsertByNode(userId, upsert);
    }

    /** 账号注销：物理删除识别任务记录（含识别出的血糖读数，属敏感健康数据）。 */
    @Transactional
    @Override
    public void purgeAccountData(Long userId) {
        taskMapper.purgeByUserId(userId);
    }

    @Override
    public void recognizeNow(Long taskId, Long userId) {
        if (taskId == null) {
            return;
        }
        // 条件更新抢任务：只有 PENDING 能被抢到，重复投递/并发消费者在这一步就被挡掉
        if (taskMapper.claimTask(taskId, userId == null ? 0L : userId) == 0) {
            log.debug("OCR 任务已被抢走或已出结果，跳过 taskId={}", taskId);
            return;
        }
        OcrTask task = taskMapper.selectById(taskId);
        if (task == null) {
            return;
        }
        // 归属以任务行上的 user_id 为准：补扫出来的信封里 userId 可能为空
        Long owner = task.getUserId();
        MediaFile media = mediaFileService.findOwnedMedia(task.getMediaId(), owner, MediaBizType.GLUCOSE);
        if (media == null) {
            updateStatus(taskId, owner, TaskStatus.FAILED, null, "血糖图片不存在或不可用");
            return;
        }
        try {
            String modelOutput = visionAnalyzer.analyze(media, SceneCode.OCR_GLUCOSE, RECOGNIZE_INSTRUCTION);
            GlucoseResult result = normalize(parseModelResult(modelOutput));
            updateStatus(taskId, owner, TaskStatus.SUCCEEDED, jsonUtils.toJson(result), null);
        } catch (RuntimeException e) {
            log.error("血糖 OCR 识别失败 taskId={} mediaId={}", taskId, media.getId(), e);
            updateStatus(taskId, owner, TaskStatus.FAILED, null, safeError(e));
        }
    }

    private GlucoseResult parseModelResult(String modelOutput) {
        if (!StringUtils.hasText(modelOutput)) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "识别服务未返回有效内容");
        }
        String resultJson = modelOutput.trim();
        int begin = resultJson.indexOf('{');
        int end = resultJson.lastIndexOf('}');
        if (begin < 0 || end <= begin) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "识别结果格式不正确");
        }
        return jsonUtils.fromJson(resultJson.substring(begin, end + 1), GlucoseResult.class);
    }

    private GlucoseResult normalize(GlucoseResult result) {
        if (result == null || !Integer.valueOf(1).equals(result.getSchemaVersion())
                || !Integer.valueOf(OcrBizType.GLUCOSE.getCode()).equals(result.getBizType())) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "识别结果版本或业务类型不正确");
        }
        int confidence = result.getConfidence() == null ? 0
                : Math.max(0, Math.min(100, result.getConfidence()));
        result.setConfidence(confidence);
        result.setRawText(truncate(result.getRawText(), RAW_TEXT_MAX_LENGTH));

        if (result.getSuggestedValue() != null) {
            if (result.getSuggestedValue().signum() <= 0
                    || result.getSuggestedValue().compareTo(new BigDecimal("40")) >= 0) {
                result.setSuggestedValue(null);
                result.setConfidence(Math.min(confidence, 30));
            } else {
                result.setSuggestedValue(result.getSuggestedValue().setScale(1, RoundingMode.HALF_UP));
            }
        }
        return result;
    }

    private void updateStatus(Long taskId,
                              Long userId,
                              TaskStatus status,
                              String resultJson,
                              String errorMsg) {
        OcrTask update = new OcrTask();
        update.setId(taskId);
        update.setUpdatedBy(userId);
        update.setTaskStatus(status.getCode());
        update.setOcrResultJson(resultJson);
        update.setErrorMsg(errorMsg);
        if (status == TaskStatus.SUCCEEDED || status == TaskStatus.FAILED) {
            update.setFinishedAt(LocalDateTime.now());
        }
        taskMapper.updateById(update);
    }

    private TaskView toView(OcrTask task) {
        GlucoseResult result = StringUtils.hasText(task.getOcrResultJson())
                ? jsonUtils.fromJson(task.getOcrResultJson(), GlucoseResult.class)
                : null;
        return TaskView.builder()
                .id(String.valueOf(task.getId()))
                .mediaId(String.valueOf(task.getMediaId()))
                .bizType(task.getBizType())
                .taskStatus(task.getTaskStatus())
                .ocrResult(result)
                .errorMsg(task.getErrorMsg())
                .finishedAt(task.getFinishedAt())
                .build();
    }

    private static String safeError(RuntimeException e) {
        String message = e instanceof BizException && StringUtils.hasText(e.getMessage())
                ? e.getMessage()
                : "识别服务暂时不可用，请手动输入";
        return truncate(message, ERROR_MAX_LENGTH);
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    /**
     * 取本轮的血糖仪照片，并把「不是你的/不存在」与「类型不对」分开报。
     *
     * <p>把餐食照、头像当血糖照传上来时，回「血糖图片不存在或不可用」会让用户以为是自己没上传成功；
     * 实际要做的是回到血糖录入入口重新拍照。
     *
     * @param mediaId 请求里的媒体 id
     * @param userId  当前用户
     * @return 可用的血糖仪照片
     * @throws BizException 404 不存在/非本人；400 是本人的文件但不是血糖照
     */
    private MediaFile findGlucosePhoto(Long mediaId, Long userId) {
        MediaFile media = mediaFileService.findOwnedMedia(mediaId, userId, MediaBizType.GLUCOSE);
        if (media != null) {
            return media;
        }
        if (mediaFileService.findOwnedMedia(mediaId, userId) != null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "这张图不是血糖仪照片，请到血糖录入入口重新拍照");
        }
        throw new BizException(ErrorCode.NOT_FOUND, "血糖图片不存在或不可用");
    }
}
