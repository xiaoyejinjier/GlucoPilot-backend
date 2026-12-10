package com.threadfit.glucopilot.ai.business.speech.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.threadfit.glucopilot.common.model.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 一条「合成好的语音」的索引。
 *
 * <p>音频本体在对象存储（{@code storageKey}），本表只做去重、命中计数与保留期管理，
 * 因此即使整表丢失也能从文本重建，不属于不可恢复的业务数据。
 *
 * <p>状态机：{@code 0 生成中} → {@code 1 就绪}；失败留在 {@code 2 失败}（下次请求会重新占位）。
 * 「生成中」这一行本身就是单飞锁：{}@code uk_tta_key} 保证同一段文本只有一个请求在合成。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("tts_audio_asset")
public class TtsAudioAsset extends BaseEntity {

    /** 文本+音色+模型+格式的 SHA-256（十六进制），业务唯一键。 */
    private String assetKey;

    /** 对象存储键；生成中为空串。 */
    private String storageKey;

    /** 音色编码。 */
    private String voiceCode;

    /** TTS 模型编码。 */
    private String modelCode;

    /** 实际参与合成的字符数（分段后是本段的字数）。 */
    private Integer charCount;

    /** 本段在整条回答里的序号，从 0 开始。 */
    private Integer segNo;

    /** 整条回答一共切了几段（同次播报的段靠它聚合）。 */
    private Integer segmentCount;

    /** 0 生成中 / 1 就绪 / 2 失败。 */
    private Integer status;

    /** 缓存命中次数。 */
    private Integer hitCount;

    /** 最近一次命中时间。 */
    private LocalDateTime lastHitAt;
}
