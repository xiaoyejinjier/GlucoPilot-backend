package com.threadfit.glucopilot.ai.business.speech.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 语音能力的配置（识别 + 播报共用一套 base-url/api-key）。
 *
 * <h2>为什么识别与播报放在同一个 properties</h2>
 * 它们通常是同一个供应商（当前是百炼 compatible-mode），共用一把密钥；
 * 拆成两份配置会让「只配了一半」变成一种常见故障——例如识别能跑、播报却报未配置。
 *
 * <p>密钥为空的回退链见 {@code SpeechTranscriptionService} 与 {@code SpeechSynthesisService}：
 * {@code ai.speech.api-key} → {@code ai.vision.api-key}。
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "ai.speech")
public class SpeechProperties {
    /** 语音能力总开关；关闭后识别与播报都返回"尚未配置"。 */
    private boolean enabled = true;
    /**
     * 供应商密钥；空则回落到 {@code ai.vision.api-key}（识别与播报是同一账号、同一把密钥）。
     *
     * <p>默认留空而不是写死一把 key：密钥只应出现在环境变量或本地配置里，
     * 代码里留默认值会让「某台机器能跑」变成「人人都在用同一个泄露的密钥」。
     */
    private String apiKey = "";
    /** OpenAI 兼容的 base-url（识别走 /chat/completions；播报不走兼容层，见 {@link Tts#getNativeBaseUrl()}）。 */
    private String baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1";
    /** 语音识别模型。 */
    private String model = "qwen3-asr-flash";
    /** 语音播报配置。 */
    private Tts tts = new Tts();

    /** 语音播报（TTS）的独立配置项。 */
    @Getter
    @Setter
    public static class Tts {
        /** 播报开关；关闭后接口返回"尚未配置"，前端按钮可隐藏。 */
        private boolean enabled = true;
        /** TTS 模型编码。 */
        private String model = "qwen3-tts-flash";
        /** 默认音色编码（qwen-tts 的 Cherry 为女声）；用户偏好为空时用它。 */
        private String voice = "Cherry";
        /**
         * 期望的输出格式，仅作「扩展名兜底」与资产键的一部分。
         *
         * <p>实测：`qwen3-tts-flash` 的原生接口不认 {@code input.format}，回传的永远是 {@code .wav}
         * 地址，所以真正的扩展名按下载地址推断，这个值只在拿不到地址扩展名时兜底。
         */
        private String format = "mp3";
        /**
         * 原生接口的 base。
         *
         * <p>不要用 {@code compatible-mode}：百炼的 OpenAI 兼容层**没有** TTS 端点
         * （{@code POST /compatible-mode/v1/audio/speech} 返回 404），播报只能走这个原生 base。
         */
        private String nativeBaseUrl = "https://dashscope.aliyuncs.com";
        /** 原生 TTS 路径：qwen3-tts 系列只在这里提供。 */
        private String nativePath = "/api/v1/services/aigc/multimodal-generation/generation";
        /**
         * 单次合成的字符上限。
         *
         * <p>超过后在句末截断而不是报错：一条 800 字的回答合成 40 秒音频没人听完，
         * 播前 600 字（约 20 秒）体验更好，剩余部分由前端按"继续播报"推进。
         */
        private int maxChars = 600;
        /** 声音资产保留天数；过期由清理任务删除对象与索引行。 */
        private int cacheDays = 30;
        /** 每人每分钟合成次数上限。 */
        private int maxPerMinute = 6;
        /** 每人每天合成次数上限（缓存命中不计入，避免重复播报被限流）。 */
        private int maxPerDay = 100;
    }
}
