package com.threadfit.glucopilot.ai.business.ocr.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

public final class OcrDtos {

    private OcrDtos() {
    }

    @Data
    public static class CreateRequest {
        @NotNull
        private Long mediaId;

        /** 1=血糖；2=餐食（本期未开放）。 */
        @NotNull
        private Integer bizType;
    }

    /**
     * 把识别结果写进血糖记录：只补「识别拿不到、只有用户知道」的三个字段。
     *
     * <p>为什么需要这个接口：识别结果本身只是 {@code suggestedValue}（一个数），
     * 落库还需要「哪天、哪个节点」。让客户端自己拼 {@code PUT /glucose-records/by-node}
     * 并手填 {@code sourceType=2} + {@code mediaId}，只要漏一个，这条血糖就再也追不回是哪张照片
     * 识出来的（溯源断链）。这里由服务端补齐来源与媒体，客户端只回答"哪天哪个节点"。</p>
     */
    @Data
    public static class ApplyRequest {
        /** 血糖节点（before_breakfast / after_breakfast / …），必须是血糖节点字典里的非餐点节点。 */
        @NotBlank
        private String nodeCode;

        /** 记到哪一天；不传按服务器当天。 */
        private LocalDate recordDate;

        /** 备注；不传时由服务端写「OCR 识别确认」。 */
        @Size(max = 256)
        private String remark;
    }

    /** 视觉模型的稳定结构化输出，同时也是 ocr_result_json 的 schemaVersion=1 契约。 */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class GlucoseResult {
        private Integer schemaVersion;
        private Integer bizType;
        private BigDecimal suggestedValue;
        private Integer confidence;
        private String rawText;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TaskView {
        /** 字符串返回，避免小程序 JavaScript 丢失 BIGINT 精度。 */
        private String id;
        private String mediaId;
        private Integer bizType;
        private Integer taskStatus;
        private GlucoseResult ocrResult;
        private String errorMsg;
        private LocalDateTime finishedAt;
    }
}
