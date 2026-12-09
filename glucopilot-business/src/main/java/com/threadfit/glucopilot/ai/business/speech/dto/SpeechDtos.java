package com.threadfit.glucopilot.ai.business.speech.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 语音识别与语音播报的请求/响应体。 */
public final class SpeechDtos {
    private SpeechDtos() { }

    /**
     * 语音识别请求。
     *
     * @param audioBase64 录音的 Base64（只收 mp3，上限 512KB 解码后）
     * @param format      固定 mp3；其他格式前端先转码
     * @param durationMs  录音时长，用于挡掉"按一下没说话"的空录音
     */
    public record Request(
            @NotBlank(message = "请先录制语音")
            @Size(max = 699052, message = "录音过大，请分段录制") String audioBase64,
            @NotBlank @Pattern(regexp = "mp3", message = "仅支持MP3录音") String format,
            @NotNull @Min(value = 500, message = "录音太短，请重新录制")
            @Max(value = 60000, message = "每段录音最多60秒") Integer durationMs) { }

    /** 识别结果：只要文本，不落音频（音频属于用户隐私，转完即弃）。 */
    public record Result(String text) { }

    /**
     * 播报合成请求。
     *
     * @param text  待播报正文（可以是整条回答）；服务端会清洗 Markdown 并按上限截断
     * @param voice 音色编码；空则用用户偏好，再空则用服务端默认
     */
    public record SynthesisRequest(
            @NotBlank(message = "没有可播报的内容")
            @Size(max = 4000, message = "内容过长，请分段播报") String text,
            @Size(max = 40, message = "音色编码过长") String voice) { }

    /**
     * 播报合成结果。
     *
     * @param assetKey 资产键（sha256），前端缓存与"继续播报"游标都用它
     * @param audioUrl 取音频的相对路径；用带 Authorization 的下载请求换取临时文件后播放
     * @param chars    实际参与合成的字符数（可能因截断小于原文）
     * @param cached   是否命中已有音频；命中时不计入每日额度
     */
    public record SynthesisResult(String assetKey, String audioUrl, int chars, boolean cached) { }
}
