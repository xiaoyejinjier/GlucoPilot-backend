package com.threadfit.glucopilot.ai.business.speech.controller;

import com.threadfit.glucopilot.ai.business.speech.dto.SpeechDtos;
import com.threadfit.glucopilot.ai.business.speech.service.SpeechSynthesisService;
import com.threadfit.glucopilot.common.api.ApiResponse;
import com.threadfit.glucopilot.common.context.RequestContext;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

/**
 * 语音播报接口：先合成拿资产键，再按资产键取 mp3。
 *
 * <p>为什么拆两个接口而不是直接返回音频流：小程序 {@code InnerAudioContext} 不能带请求头，
 * 而音频又必须鉴权。拆开之后前端用带 Authorization 的 {@code wx.downloadFile} 换临时文件再播，
 * 既能鉴权，也能让同一段音频在本地二次播放不再请求服务端。
 */
@RestController
@RequiredArgsConstructor
public class SpeechSynthesisController {

    private final SpeechSynthesisService service;

    /**
     * 合成一段播报。
     *
     * @param request 待播报文本（可含 Markdown，服务端会清洗）与可选音色
     * @return 资产键、取音频路径、实际字符数、是否命中缓存
     */
    @PostMapping("/api/v1/speech-syntheses")
    public ApiResponse<SpeechDtos.SynthesisResult> synthesize(
            @Valid @RequestBody SpeechDtos.SynthesisRequest request) {
        return ApiResponse.ok(service.synthesize(RequestContext.requireUserId(), request));
    }

    /**
     * 取音频字节。
     *
     * <p>响应带 {@code private, max-age} 缓存头：同一用户重复播同一句时，客户端可直接用本地缓存，
     * 不必再打到服务端（音频内容按资产键不可变，缓存是安全的）。
     *
     * <p>Content-Type 按实际存储的扩展名给（{@code qwen3-tts} 现在固定回 wav，写死 audio/mpeg 会播不出声）。
     *
     * @param assetKey 合成返回的 64 位十六进制资产键
     * @return 音频字节流
     */
    @GetMapping("/api/v1/speech-syntheses/{assetKey}")
    public ResponseEntity<byte[]> audio(@PathVariable String assetKey) {
        RequestContext.requireUserId();
        SpeechSynthesisService.AudioPayload audio = service.play(assetKey);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(audio.contentType()))
                .cacheControl(CacheControl.maxAge(Duration.ofDays(7)).cachePrivate())
                .body(audio.bytes());
    }
}
