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
        /**
         * TTS 模型编码。
         *
         * <p>用 {@code qwen-audio-3.1-tts-flash}（专用 TTS 端点）而不是早期的 {@code qwen3-tts-flash}：
         * 后者只挂在 multimodal-generation 上，返回固定 wav、语速不可调；前者默认就回 mp3，
         * 还支持 {@code rate}/{@code sample_rate}/{@code enable_markdown_filter}。
         */
        private String model = "qwen-audio-3.1-tts-flash";
        /**
         * 默认音色编码；用户偏好为空时用它。
         *
         * <p>音色 ID 是**跟模型绑定**的：旧模型的 {@code Cherry} 在这个模型上会报
         * {@code Engine error [411]}，必须换该模型音色表里的 ID（{@code longanhuan_v3.1} 为女声）。
         */
        private String voice = "longanhuan_v3.1";
        /**
         * 输出音频格式；专用端点真的认这个参数（实测 mp3 只有 wav 的 1/8 体积）。
         *
         * <p>它同时是资产键的一部分：换格式等于换资产，不会读到旧格式的缓存。
         */
        private String format = "mp3";
        /** 语速，0.5~2.0；1.2 是实测「既不赶也不拖」的值（默认 1.0 偏慢）。 */
        private double rate = 1.2D;
        /** 采样率（Hz）；24000 足够语音清晰，再高只是变大。 */
        private int sampleRate = 24000;
        /**
         * 是否让上游顺带过滤 Markdown。
         *
         * <p>我们自己的 {@link com.threadfit.glucopilot.ai.business.speech.support.SpeechTextSanitizer}
         * 仍是第一道清洗（还要处理表格/代码块/长度），这里开着只作兜底。
         */
        private boolean markdownFilter = true;
        /**
         * 原生接口的 base。
         *
         * <p>不要用 {@code compatible-mode}：百炼的 OpenAI 兼容层**没有** TTS 端点
         * （{@code POST /compatible-mode/v1/audio/speech} 返回 404），播报只能走这个原生 base。
         */
        private String nativeBaseUrl = "https://dashscope.aliyuncs.com";
        /**
         * 原生 TTS 路径。
         *
         * <p>Qwen-Audio-TTS 的专用端点；{@code input.format} 在这里才生效（默认 mp3）。
         */
        private String nativePath = "/api/v1/services/audio/tts/SpeechSynthesizer";
        /**
         * 整条回答的字符上限（**不是单段上限**，单段由 {@code segment-chars} 控制）。
         *
         * <p>这是防"超长文本把一次请求拖垮"的安全网，正常回答远小于此：真正决定每次
         * 上游请求字数的是分段（首段 {@code first-segment-chars}、其余 {@code segment-chars}），
         * 所以把上限设成 2000 不会让单次上游调用变大，只是**不再把长回答的后半截丢掉**。
         *
         * <p>历史教训：这里原来是 600，配合 80/240 的分段，导致一条 916 字的回答在
         * 「第二步：等待 15 分钟复测血糖」处被截断，用户听到一半就没声了。
         */
        private int maxChars = 2000;
        /**
         * 首段字符上限：整条回答的第一段按这个上限切，比其他段短。
         *
         * <p>首段决定「点播报后多久出声」：上游合成一段 3~6 秒，切成 80 字能把首播压到 3 秒内，
         * 后续段再由客户端边播边预取补上。这是流式 TTS 的通用做法（首段短、后续段长）。
         */
        private int firstSegmentChars = 80;
        /**
         * 后续段字符上限：首段之后每段的长度。
         *
         * <p>240 字约 20~40 秒音频。调大能减少段数与下载次数（597 字从 7 段降到 4 段），
         * 代价是单段下载/播放失败的粒度变粗；调小则反之。
         */
        private int segmentChars = 240;
        /**
         * 分段并发的上限：一次请求里的多段最多同时打几个上游请求。
         *
         * <p>并发能把 7 段 × 4 秒的串行 26 秒压到 ~10 秒；但上游按 QPS 限流，
         * 全量并发会被拒绝，所以设成小常数（4）而不是「等于段数」。
         * 2000 字上限约 9 段，4 路并发 ≈ 3 批 ≈ 12 秒，仍在客户端 60 秒超时内。
         */
        private int synthesizeParallelism = 4;
        /** 声音资产保留天数；过期由清理任务删除对象与索引行。 */
        private int cacheDays = 30;
        /** 每人每分钟合成次数上限。 */
        private int maxPerMinute = 6;
        /** 每人每天合成次数上限（缓存命中不计入，避免重复播报被限流）。 */
        private int maxPerDay = 100;
    }
}
