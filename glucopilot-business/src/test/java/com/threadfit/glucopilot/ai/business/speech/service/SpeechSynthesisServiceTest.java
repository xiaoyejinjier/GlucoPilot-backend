package com.threadfit.glucopilot.ai.business.speech.service;

import com.threadfit.glucopilot.ai.business.speech.config.SpeechProperties;
import com.threadfit.glucopilot.ai.config.properties.AIProperties;
import com.threadfit.glucopilot.ai.business.speech.dto.SpeechDtos;
import com.threadfit.glucopilot.ai.business.speech.entity.TtsAudioAsset;
import com.threadfit.glucopilot.ai.business.speech.mapper.TtsAudioAssetMapper;
import com.threadfit.glucopilot.ai.business.speech.support.SpeechTextSanitizer;
import com.threadfit.glucopilot.ai.support.lock.AiConcurrencyPolicy;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.file.storage.ObjectStorageService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** {@link SpeechSynthesisService}：缓存命中、单飞占位、失败释放与限流。 */
class SpeechSynthesisServiceTest {

    private SpeechProperties properties;
    private AIProperties aiProperties;
    private AiConcurrencyPolicy policy;
    private ObjectStorageService storage;
    private TtsAudioAssetMapper mapper;
    private SpeechSynthesisService service;

    @BeforeEach
    void setUp() {
        properties = new SpeechProperties();
        properties.setApiKey("sk-test");
        aiProperties = new AIProperties();
        policy = mock(AiConcurrencyPolicy.class);
        storage = mock(ObjectStorageService.class);
        mapper = mock(TtsAudioAssetMapper.class);
        service = Mockito.spy(new SpeechSynthesisService(properties, policy, storage, mapper, aiProperties,
                mock(RestClient.class)));
    }

    @Test
    @DisplayName("音频已存在时直接复用：不合成、不限额、命中计数 +1")
    void reusesCachedAudio() {
        when(mapper.selectByKey(anyString())).thenReturn(ready("tts/2026/12/key.mp3", 1L));

        SpeechDtos.SynthesisResult result =
                service.synthesize(1L, new SpeechDtos.SynthesisRequest("餐后两小时记得测血糖。", null));

        assertThat(result.cached()).isTrue();
        assertThat(result.audioUrl()).endsWith(result.assetKey());
        verify(mapper).touchHit(anyString());
        verify(service, never()).synthesizeAudio(anyString(), anyString(), anyString(), anyString());
        verify(policy, never()).checkSynthesisLimits(anyLong(), Mockito.anyInt(), Mockito.anyInt());
    }

    @Test
    @DisplayName("首次合成：落对象存储、标就绪、返回未命中")
    void generatesOnceAndStores() {
        when(mapper.selectByKey(anyString())).thenReturn(null);
        SpeechSynthesisService.Audio audio =
                new SpeechSynthesisService.Audio(new byte[2048], "wav", "audio/wav");
        doReturn(audio).when(service).synthesizeAudio(anyString(), anyString(), anyString(), anyString());

        SpeechDtos.SynthesisResult result =
                service.synthesize(7L, new SpeechDtos.SynthesisRequest("**多喝水**。", "Cherry"));

        assertThat(result.cached()).isFalse();
        assertThat(result.chars()).isEqualTo("多喝水".length());
        ArgumentCaptor<String> storageKey = ArgumentCaptor.forClass(String.class);
        verify(storage).putObject(storageKey.capture(), eq(audio.bytes()), eq("audio/wav"));
        assertThat(storageKey.getValue()).startsWith("tts/").endsWith(".wav").contains(result.assetKey());
        verify(mapper).markReady(eq(result.assetKey()), eq(storageKey.getValue()), eq(7L));
        verify(mapper).insert(any(TtsAudioAsset.class));
    }

    @Test
    @DisplayName("只有代码块的回答没有可念内容：400，不调上游")
    void rejectsEmptySpeech() {
        assertThatThrownBy(() -> service.synthesize(1L,
                new SpeechDtos.SynthesisRequest("```java\nint a = 1;\n```", null)))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("没有可播报");
        verify(service, never()).synthesizeAudio(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("未配置密钥时明确拒绝，而不是静默失败")
    void rejectsWhenNotConfigured() {
        properties.setApiKey("  ");
        aiProperties.getVision().setApiKey("");
        assertThatThrownBy(() -> service.synthesize(1L, new SpeechDtos.SynthesisRequest("你好。", null)))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("尚未配置");
    }

    @Test
    @DisplayName("语音密钥为空时复用视觉/多模态密钥：识别与播报是同一把密钥")
    void fallsBackToVisionKey() {
        properties.setApiKey("");
        aiProperties.getVision().setApiKey("sk-vision");
        when(mapper.selectByKey(anyString())).thenReturn(null);
        doReturn(new SpeechSynthesisService.Audio(new byte[1024], "wav", "audio/wav"))
                .when(service).synthesizeAudio(anyString(), anyString(), anyString(), anyString());

        SpeechDtos.SynthesisResult result =
                service.synthesize(3L, new SpeechDtos.SynthesisRequest("该测血糖了。", null));

        assertThat(result.cached()).isFalse();
        verify(service).synthesizeAudio(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("未解析的 ${...} 占位符当作未配置，不会把字面量发给上游")
    void treatsPlaceholderAsMissing() {
        properties.setApiKey("${AI_SPEECH_API_KEY:}");
        aiProperties.getVision().setApiKey("${AI_VISION_API_KEY:}");
        assertThatThrownBy(() -> service.synthesize(1L, new SpeechDtos.SynthesisRequest("你好。", null)))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("尚未配置");
    }

    @Test
    @DisplayName("限流异常原样抛出（由全局异常处理成 429）")
    void propagatesRateLimit() {
        when(mapper.selectByKey(anyString())).thenReturn(null);
        doThrow(new BizException(ErrorCode.TOO_MANY_REQUESTS, "语音播报太频繁"))
                .when(policy).checkSynthesisLimits(anyLong(), Mockito.anyInt(), Mockito.anyInt());

        assertThatThrownBy(() -> service.synthesize(1L, new SpeechDtos.SynthesisRequest("你好。", null)))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("频繁");
        verify(service, never()).synthesizeAudio(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("合成失败：占位行标失败，下次可重试")
    void marksFailedOnUpstreamError() {
        when(mapper.selectByKey(anyString())).thenReturn(null);
        doThrow(new BizException(ErrorCode.SERVICE_UNAVAILABLE, "上游 500"))
                .when(service).synthesizeAudio(anyString(), anyString(), anyString(), anyString());

        assertThatThrownBy(() -> service.synthesize(1L, new SpeechDtos.SynthesisRequest("你好。", null)))
                .isInstanceOf(BizException.class);

        verify(mapper).markFailed(anyString(), eq(1L));
        verify(mapper, never()).markReady(anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("别人正在合成同一句：等它就绪后复用，不重复付费")
    void waitsForConcurrentSynthesis() {
        TtsAudioAsset running = ready("", 99L);
        running.setStatus(0);
        when(mapper.selectByKey(anyString())).thenReturn(running, ready("tts/2026/12/x.mp3", 99L));

        SpeechDtos.SynthesisResult result =
                service.synthesize(1L, new SpeechDtos.SynthesisRequest("同一句话。", null));

        assertThat(result.cached()).isTrue();
        verify(service, never()).synthesizeAudio(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("非法资产键一律 404，不泄露存在性")
    void rejectsBadAssetKey() {
        assertThatThrownBy(() -> service.load("not-a-key")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.load(null)).isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("资产键随音色变化，同文本不同音色是两份缓存")
    void assetKeyDependsOnVoice() {
        assertThat(SpeechSynthesisService.assetKey("你好", "Cherry", "m", "mp3"))
                .isNotEqualTo(SpeechSynthesisService.assetKey("你好", "Ethan", "m", "mp3"));
    }

    @Test
    @DisplayName("扩展名按下载地址推断，地址没有扩展名时退回配置")
    void infersExtensionFromUrl() {
        assertThat(SpeechSynthesisService.extensionOf(
                "http://x.oss-cn-beijing.aliyuncs.com/a/b.wav?Expires=1&Signature=2", "mp3"))
                .isEqualTo("wav");
        assertThat(SpeechSynthesisService.extensionOf("http://x.oss-cn-beijing.aliyuncs.com/a/b", "mp3"))
                .isEqualTo("mp3");
        assertThat(SpeechSynthesisService.extensionOf(null, "mp3")).isEqualTo("mp3");
    }

    @Test
    @DisplayName("内容类型跟着扩展名走：wav 写成 audio/mpeg 会「有文件但播不出声」")
    void mapsContentType() {
        assertThat(SpeechSynthesisService.contentTypeOf("wav")).isEqualTo("audio/wav");
        assertThat(SpeechSynthesisService.contentTypeOf("MP3")).isEqualTo("audio/mpeg");
        assertThat(SpeechSynthesisService.contentTypeOf("xyz")).isEqualTo("application/octet-stream");
    }

    @Test
    @DisplayName("取音频：Content-Type 由存储键扩展名决定，wav 不再谎报成 mp3")
    void playUsesRealContentType() {
        when(mapper.selectByKey(anyString())).thenReturn(ready("tts/2026/12/x.wav", 1L));
        when(storage.getObject("tts/2026/12/x.wav")).thenReturn(new byte[4096]);

        SpeechSynthesisService.AudioPayload audio = service.play("a".repeat(64));

        assertThat(audio.bytes()).hasSize(4096);
        assertThat(audio.contentType()).isEqualTo("audio/wav");
    }

    @Test
    @DisplayName("长文本切成多段：每段一条资产，返回顺序与原文一致、段字符数相加等于总字符数")
    void splitsLongTextIntoSegments() {
        properties.getTts().setFirstSegmentChars(40);
        properties.getTts().setSegmentChars(40);
        when(mapper.selectByKey(anyString())).thenReturn(null);
        doReturn(new SpeechSynthesisService.Audio(new byte[1024], "mp3", "audio/mpeg"))
                .when(service).synthesizeAudio(anyString(), anyString(), anyString(), anyString());
        String first = "血糖".repeat(14) + "。";
        String second = "饮食".repeat(14) + "。";
        String third = "运动".repeat(14) + "。";

        SpeechDtos.SynthesisResult result =
                service.synthesize(9L, new SpeechDtos.SynthesisRequest(first + second + third, null));

        assertThat(result.segments()).hasSize(3);
        assertThat(result.segments().stream().mapToInt(SpeechDtos.SynthesisSegment::chars).sum())
                .isEqualTo(result.chars());
        for (SpeechDtos.SynthesisSegment segment : result.segments()) {
            assertThat(segment.chars()).isLessThanOrEqualTo(40);
            assertThat(segment.audioUrl()).endsWith(segment.assetKey());
        }
        assertThat(result.assetKey()).isEqualTo(result.segments().get(0).assetKey());
        assertThat(result.cached()).isFalse();
    }

    @Test
    @DisplayName("长回答不被上限吞掉：900 字仍整段念完，段字符数相加等于原文（回归 600 字截断）")
    void keepsLongAnswerWhole() {
        when(mapper.selectByKey(anyString())).thenReturn(ready("tts/2026/12/key.mp3", 1L));
        // 一句 28 字，重复 30 次 ≈ 840 字，明显跨过旧上限 600
        String sentence = "血糖偏低时先吃十五克碳水再等待十五分钟复测一次看看。";
        String text = sentence.repeat(30);

        SpeechDtos.SynthesisResult result =
                service.synthesize(1L, new SpeechDtos.SynthesisRequest(text, null));

        int cleaned = SpeechTextSanitizer.clean(text, properties.getTts().getMaxChars()).length();
        assertThat(cleaned).isGreaterThan(600);
        assertThat(result.chars()).isEqualTo(cleaned);
        assertThat(result.segments().size()).isGreaterThan(3);
        assertThat(result.segments().stream().mapToInt(SpeechDtos.SynthesisSegment::chars).sum())
                .isEqualTo(cleaned);
        // 最后一段存在，说明没有在后半截被截掉
        assertThat(result.segments().get(result.segments().size() - 1).chars()).isPositive();
    }

    @Test
    @DisplayName("上限仍然是安全网：调小后按句截断，不会把超长文本整段送上游")
    void stillTruncatesWhenLimitIsSmall() {
        properties.getTts().setMaxChars(120);
        when(mapper.selectByKey(anyString())).thenReturn(ready("tts/2026/12/key.mp3", 1L));
        String text = "血糖偏低时先吃十五克碳水，再等待十五分钟复测一次看看。".repeat(10);

        SpeechDtos.SynthesisResult result =
                service.synthesize(1L, new SpeechDtos.SynthesisRequest(text, null));

        assertThat(result.chars()).isLessThanOrEqualTo(120).isPositive();
    }

    @Test
    @DisplayName("多段只计一次限流：一条 3 段的回答不该吃掉 3 次配额")
    void chargesQuotaOncePerRequest() {
        properties.getTts().setFirstSegmentChars(40);
        properties.getTts().setSegmentChars(40);
        when(mapper.selectByKey(anyString())).thenReturn(null);
        doReturn(new SpeechSynthesisService.Audio(new byte[1024], "mp3", "audio/mpeg"))
                .when(service).synthesizeAudio(anyString(), anyString(), anyString(), anyString());
        String text = "血糖".repeat(14) + "。" + "饮食".repeat(14) + "。" + "运动".repeat(14) + "。";

        SpeechDtos.SynthesisResult result =
                service.synthesize(9L, new SpeechDtos.SynthesisRequest(text, null));

        assertThat(result.segments()).hasSize(3);
        verify(policy, Mockito.times(1)).checkSynthesisLimits(anyLong(), Mockito.anyInt(), Mockito.anyInt());
    }

    @Test
    @DisplayName("部分段命中缓存：整体 cached=false，只对未命中的段调上游")
    void mixesCachedAndFreshSegments() {
        properties.getTts().setFirstSegmentChars(40);
        properties.getTts().setSegmentChars(40);
        String first = "血糖".repeat(14) + "。";
        String second = "饮食".repeat(14) + "。";
        TtsAudioAsset cached = ready("tts/2026/12/first.mp3", 1L);
        cached.setAssetKey(SpeechSynthesisService.assetKey(first, properties.getTts().getVoice(),
                properties.getTts().getModel(), properties.getTts().getFormat()));
        when(mapper.selectByKey(anyString())).thenReturn(null);
        when(mapper.selectByKey(eq(cached.getAssetKey()))).thenReturn(cached);
        doReturn(new SpeechSynthesisService.Audio(new byte[1024], "mp3", "audio/mpeg"))
                .when(service).synthesizeAudio(anyString(), anyString(), anyString(), anyString());

        SpeechDtos.SynthesisResult result = service.synthesize(9L,
                new SpeechDtos.SynthesisRequest(first + second, null));

        assertThat(result.cached()).isFalse();
        assertThat(result.segments()).hasSize(2);
        assertThat(result.segments().get(0).assetKey()).isEqualTo(cached.getAssetKey());
        verify(service, Mockito.times(1))
                .synthesizeAudio(anyString(), anyString(), anyString(), anyString());
    }

    private static TtsAudioAsset ready(String storageKey, long createdBy) {
        TtsAudioAsset asset = new TtsAudioAsset();
        asset.setAssetKey("a".repeat(64));
        asset.setStorageKey(storageKey);
        asset.setStatus(1);
        asset.setCreatedBy(createdBy);
        return asset;
    }
}
