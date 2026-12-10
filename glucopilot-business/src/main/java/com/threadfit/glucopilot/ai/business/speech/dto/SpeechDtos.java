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
     * 一个可播报的音频段。
     *
     * @param assetKey 段资产键（sha256），也是下载路径的最后一段
     * @param audioUrl 取音频的相对路径
     * @param chars    本段字符数
     */
    public record SynthesisSegment(String assetKey, String audioUrl, int chars) { }

    /**
     * 播报合成结果。
     *
     * <h2>为什么是"段"而不是"一个文件"</h2>
     * 一条 600 字的回答合成成单个音频有好几分钟、几十 MB，小程序下载会超时、长音频播放会中断。
     * 服务端按句切成 ≤{@code segment-chars} 的小段、每段独立缓存，前端把 {@code segments}
     * 顺序连播即可（还能一边播一边预取下一段）。
     *
     * <p>{@code assetKey/audioUrl} 是**第一段**的副本，只为兼容「只播一段」的旧调用方。
     *
     * @param assetKey 第一段的资产键
     * @param audioUrl 第一段的下载路径
     * @param chars    实际参与合成的总字符数（可能因截断小于原文）
     * @param cached   是否全部命中缓存；只要有一段现合成，就是 false
     * @param segments 按播放顺序排列的段
     */
    public record SynthesisResult(String assetKey, String audioUrl, int chars, boolean cached,
                                  java.util.List<SynthesisSegment> segments) { }
}
