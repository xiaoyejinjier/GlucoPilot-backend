package com.threadfit.glucopilot.ai.business.ocr.service;

import com.threadfit.glucopilot.ai.business.ocr.dto.OcrDtos;
import com.threadfit.glucopilot.ai.business.ocr.entity.OcrTask;
import com.threadfit.glucopilot.ai.business.ocr.mapper.OcrTaskMapper;
import com.threadfit.glucopilot.ai.scene.SceneCode;
import com.threadfit.glucopilot.ai.vision.VisionAnalyzer;
import com.threadfit.glucopilot.common.enums.CodeEnum;
import com.threadfit.glucopilot.glucose.dto.GlucoseDtos;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.common.idempotency.IdempotencyStore;
import com.threadfit.glucopilot.common.util.JsonUtils;
import com.threadfit.glucopilot.file.entity.MediaFile;
import com.threadfit.glucopilot.file.service.MediaFileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.threadfit.glucopilot.ai.business.ocr.service.impl.OcrTaskServiceImpl;

class OcrTaskServiceTest {

    private final OcrTaskMapper taskMapper = mock(OcrTaskMapper.class);
    private final MediaFileService mediaFileService = mock(MediaFileService.class);
    private final VisionAnalyzer visionAnalyzer = mock(VisionAnalyzer.class);
    private final JsonUtils jsonUtils = new JsonUtils(new ObjectMapper());
    private final IdempotencyStore idempotencyStore = mock(IdempotencyStore.class);
    private final com.threadfit.glucopilot.glucose.record.service.GlucoseRecordService glucoseRecordService =
            mock(com.threadfit.glucopilot.glucose.record.service.GlucoseRecordService.class);
    private final Executor directExecutor = Runnable::run;
    /** 返回 false = 队列没开，走本地线程池（本类的用例正是要覆盖这条降级路径）。 */
    private final com.threadfit.glucopilot.ai.business.ocr.mq.OcrTaskJobs taskJobs =
            mock(com.threadfit.glucopilot.ai.business.ocr.mq.OcrTaskJobs.class);

    private OcrTaskService service;

    @BeforeEach
    void setUp() {
        service = new OcrTaskServiceImpl(taskMapper, mediaFileService, visionAnalyzer,
                jsonUtils, idempotencyStore, directExecutor, taskJobs, glucoseRecordService);
        when(taskJobs.publish(any(), any())).thenReturn(false);
        // 认领：条件更新抢到任务（抢不到时整条链路应当直接返回，另有专门用例）
        when(taskMapper.claimTask(any(), any())).thenReturn(1);
        when(taskMapper.selectById(any())).thenAnswer(invocation -> {
            OcrTask task = new OcrTask();
            task.setId(invocation.getArgument(0));
            task.setUserId(7L);
            task.setMediaId(1001L);
            task.setBizType(1);
            task.setTaskStatus(CodeEnum.TaskStatus.RUNNING.getCode());
            return task;
        });
    }

    @Test
    void createsTaskAndStoresNormalizedRecognitionResult() {
        MediaFile media = glucoseMedia(1001L);
        when(mediaFileService.findOwnedMedia(1001L, 7L, CodeEnum.MediaBizType.GLUCOSE))
                .thenReturn(media);
        when(taskMapper.insert(any(OcrTask.class))).thenAnswer(invocation -> {
            OcrTask row = invocation.getArgument(0);
            row.setId(88L);
            return 1;
        });
        when(visionAnalyzer.analyze(eq(media), eq(SceneCode.OCR_GLUCOSE), any()))
                .thenReturn("```json\n{\"schemaVersion\":1,\"bizType\":1,"
                        + "\"suggestedValue\":6.24,\"confidence\":110,\"rawText\":\"6.2 mmol/L\"}\n```");

        OcrDtos.TaskView created = service.create(request(1001L, 1), 7L);

        assertEquals("88", created.getId());
        assertEquals(CodeEnum.TaskStatus.PENDING.getCode(), created.getTaskStatus());

        ArgumentCaptor<OcrTask> updates = ArgumentCaptor.forClass(OcrTask.class);
        verify(taskMapper, org.mockito.Mockito.times(1)).updateById(updates.capture());
        OcrTask finished = updates.getAllValues().get(0);
        assertEquals(CodeEnum.TaskStatus.SUCCEEDED.getCode(), finished.getTaskStatus());
        OcrDtos.GlucoseResult result = jsonUtils.fromJson(finished.getOcrResultJson(), OcrDtos.GlucoseResult.class);
        assertEquals(new BigDecimal("6.2"), result.getSuggestedValue());
        assertEquals(100, result.getConfidence());
    }

    @Test
    void outOfRangeModelValueBecomesUnreadableInsteadOfBeingSaved() {
        MediaFile media = glucoseMedia(1001L);
        when(mediaFileService.findOwnedMedia(1001L, 7L, CodeEnum.MediaBizType.GLUCOSE))
                .thenReturn(media);
        when(taskMapper.insert(any(OcrTask.class))).thenAnswer(invocation -> {
            OcrTask row = invocation.getArgument(0);
            row.setId(89L);
            return 1;
        });
        when(visionAnalyzer.analyze(eq(media), eq(SceneCode.OCR_GLUCOSE), any()))
                .thenReturn("{\"schemaVersion\":1,\"bizType\":1,"
                        + "\"suggestedValue\":99,\"confidence\":95,\"rawText\":\"99\"}");

        service.create(request(1001L, 1), 7L);

        ArgumentCaptor<OcrTask> updates = ArgumentCaptor.forClass(OcrTask.class);
        verify(taskMapper, org.mockito.Mockito.times(1)).updateById(updates.capture());
        OcrDtos.GlucoseResult result = jsonUtils.fromJson(
                updates.getAllValues().get(0).getOcrResultJson(), OcrDtos.GlucoseResult.class);
        assertNull(result.getSuggestedValue());
        assertTrue(result.getConfidence() <= 30);
    }

    @Test
    void rejectsMealOcrAndForeignMedia() {
        assertThrows(BizException.class, () -> service.create(request(1001L, 2), 7L));
        assertThrows(BizException.class, () -> service.create(request(1001L, 1), 7L));
    }

    private static OcrDtos.CreateRequest request(Long mediaId, int bizType) {
        OcrDtos.CreateRequest request = new OcrDtos.CreateRequest();
        request.setMediaId(mediaId);
        request.setBizType(bizType);
        return request;
    }

    private static MediaFile glucoseMedia(Long id) {
        MediaFile media = new MediaFile();
        media.setId(id);
        media.setUserId(7L);
        media.setBizType(CodeEnum.MediaBizType.GLUCOSE.getCode());
        media.setFileStatus(1);
        media.setStorageKey("2/2026/10/7/image.jpg");
        media.setMimeType("image/jpeg");
        media.setSizeBytes(1024L);
        return media;
    }

    // ---------------------------------------------------------------- apply：识别结果确认入库

    @Test
    void applyRejectsTaskOfAnotherUser() {
        when(taskMapper.selectOne(any())).thenReturn(null);

        BizException ex = assertThrows(BizException.class,
                () -> service.apply(88L, applyRequest("breakfast"), 7L));

        assertTrue(ex.getMessage().contains("不存在或不属于当前用户"));
        verify(glucoseRecordService, org.mockito.Mockito.never()).upsertByNode(any(), any());
    }

    @Test
    void applyRejectsUnfinishedTask() {
        when(taskMapper.selectOne(any())).thenReturn(task(CodeEnum.TaskStatus.RUNNING.getCode(), null));

        BizException ex = assertThrows(BizException.class,
                () -> service.apply(88L, applyRequest("breakfast"), 7L));

        assertTrue(ex.getMessage().contains("尚未完成"));
        verify(glucoseRecordService, org.mockito.Mockito.never()).upsertByNode(any(), any());
    }

    @Test
    void applyRejectsResultWithoutUsableValue() {
        when(taskMapper.selectOne(any())).thenReturn(task(CodeEnum.TaskStatus.SUCCEEDED.getCode(),
                "{\"schemaVersion\":1,\"bizType\":1,\"suggestedValue\":null,\"confidence\":20}"));

        BizException ex = assertThrows(BizException.class,
                () -> service.apply(88L, applyRequest("breakfast"), 7L));

        assertTrue(ex.getMessage().contains("没有可用数值"));
        verify(glucoseRecordService, org.mockito.Mockito.never()).upsertByNode(any(), any());
    }

    @Test
    void applyWritesGlucoseRecordWithOcrSourceAndMediaId() {
        when(taskMapper.selectOne(any())).thenReturn(task(CodeEnum.TaskStatus.SUCCEEDED.getCode(),
                "{\"schemaVersion\":1,\"bizType\":1,\"suggestedValue\":6.2,\"confidence\":95}"));
        when(glucoseRecordService.upsertByNode(any(), any()))
                .thenReturn(GlucoseDtos.UpsertResult.builder().id("501").created(true).build());

        GlucoseDtos.UpsertResult result = service.apply(88L, applyRequest("breakfast"), 7L);

        assertEquals("501", result.getId());
        ArgumentCaptor<GlucoseDtos.UpsertRequest> captor =
                ArgumentCaptor.forClass(GlucoseDtos.UpsertRequest.class);
        verify(glucoseRecordService).upsertByNode(eq(7L), captor.capture());
        GlucoseDtos.UpsertRequest written = captor.getValue();
        assertEquals("breakfast", written.getNodeCode());
        assertEquals(new BigDecimal("6.2"), written.getGlucoseValue());
        assertEquals(CodeEnum.GlucoseSourceType.OCR.getCode(), written.getSourceType());
        assertEquals(1001L, written.getMediaId());
        assertEquals("OCR 识别确认", written.getRemark());
    }

    private static OcrDtos.ApplyRequest applyRequest(String nodeCode) {
        OcrDtos.ApplyRequest request = new OcrDtos.ApplyRequest();
        request.setNodeCode(nodeCode);
        return request;
    }

    private static OcrTask task(Integer status, String resultJson) {
        OcrTask task = new OcrTask();
        task.setId(88L);
        task.setUserId(7L);
        task.setMediaId(1001L);
        task.setBizType(1);
        task.setTaskStatus(status);
        task.setOcrResultJson(resultJson);
        return task;
    }
}
