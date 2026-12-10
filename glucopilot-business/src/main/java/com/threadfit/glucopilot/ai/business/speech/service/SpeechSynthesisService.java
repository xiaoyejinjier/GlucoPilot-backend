package com.threadfit.glucopilot.ai.business.speech.service;

import com.threadfit.glucopilot.ai.business.speech.config.SpeechProperties;
import com.threadfit.glucopilot.ai.business.speech.dto.SpeechDtos;
import com.threadfit.glucopilot.ai.business.speech.entity.TtsAudioAsset;
import com.threadfit.glucopilot.ai.business.speech.mapper.TtsAudioAssetMapper;
import com.threadfit.glucopilot.ai.business.speech.support.SpeechTextSanitizer;
import com.threadfit.glucopilot.ai.business.speech.support.SpeechTextSegmenter;
import com.threadfit.glucopilot.ai.config.properties.AIProperties;
import com.threadfit.glucopilot.ai.support.lock.AiConcurrencyPolicy;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.file.storage.ObjectStorageService;
import com.threadfit.glucopilot.file.vo.FileVos;

import lombok.extern.slf4j.Slf4j;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.annotation.PreDestroy;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 语音播报（TTS）的合成、缓存与读取。
 *
 * <h2>一句话链路</h2>
 * 清洗文本 → 算资产键 → 查缓存 → 未命中则占位（唯一键单飞）→ 调百炼 TTS → 存对象存储 → 回资产键。
 *
 * <h2>为什么要有缓存与单飞</h2>
 * 回答里的模板句（"已记录，请注意餐后 2 小时血糖"）在人群里高度重复；
 * 不缓存则每次播报都付一次合成费与 1~3 秒等待，缓存后同一句话第二次是毫秒级。
 * 单飞靠 {@code uk_tta_key} 唯一键而不是 Redis 锁：多实例、重启、Redis 故障都不影响正确性。
 *
 * <h2>失败语义</h2>
 * 上游 5xx/超时 → {@link ErrorCode#SERVICE_UNAVAILABLE}（前端提示稍后再试）；
 * 未配置 → 同码但消息指出未启用；文本为空/超限 → {@link ErrorCode#BAD_REQUEST}。
 * 失败会释放占位行，下次请求重新合成，不会把一句话永久钉在失败态。
 */
@Slf4j
@Service
public class SpeechSynthesisService {

    /** 轮询「别人正在生成」的最大等待：够覆盖一次正常合成（实测 1~3 秒）。 */
    private static final int WAIT_ROUNDS = 12;
    /** 每轮等待毫秒。 */
    private static final long WAIT_MILLIS = 200L;
    /** 一个汉字对应约 4 个 TTS token 的粗算，用于日志与测试断言。 */
    private static final String AUDIO_CONTENT_TYPE = MediaType.parseMediaType("audio/mpeg").toString();
    /** 解析上游响应体（原生接口回 JSON，不是音频流）。 */
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * 上游回传的音频本体与格式信息。
     *
     * @param bytes       音频字节（已校验 ≥512 字节）
     * @param extension   扩展名（无点、小写）
     * @param contentType 对应的 MIME 类型
     */
    record Audio(byte[] bytes, String extension, String contentType) {
    }

    /**
     * 播放所需的本体：字节 + 内容类型（wav 与 mp3 的 Content-Type 不同，写错会"有文件但播不出声"）。
     *
     * @param bytes       音频字节
     * @param contentType MIME 类型
     */
    public record AudioPayload(byte[] bytes, String contentType) {
    }

    private final SpeechProperties properties;
    private final AiConcurrencyPolicy concurrencyPolicy;
    private final ObjectStorageService storage;
    private final TtsAudioAssetMapper assetMapper;
    private final AIProperties aiProperties;
    private final RestClient client;
    /** 分段合成的执行器：生产是有界线程池，单测是同步执行。 */
    private final Executor synthesizeExecutor;
    /** 生产线程池；单测为 null（无需关闭）。 */
    private final ThreadPoolExecutor synthesizePool;

    /** 测试构造：注入 RestClient 替身，避免单测真的连上游。 */
    SpeechSynthesisService(SpeechProperties properties,
                           AiConcurrencyPolicy concurrencyPolicy,
                           ObjectStorageService storage,
                           TtsAudioAssetMapper assetMapper,
                           AIProperties aiProperties,
                           RestClient client) {
        this(properties, concurrencyPolicy, storage, assetMapper, aiProperties, client, Runnable::run);
    }

    /**
     * 全参构造：额外指定分段执行器。
     *
     * @param properties         语音配置
     * @param concurrencyPolicy  限流/额度
     * @param storage            对象存储（音频本体）
     * @param assetMapper        资产索引
     * @param aiProperties       AI 公共配置（取密钥）
     * @param client             上游 HTTP 客户端
     * @param synthesizeExecutor 分段合成执行器；单测传同步执行器
     */
    SpeechSynthesisService(SpeechProperties properties,
                           AiConcurrencyPolicy concurrencyPolicy,
                           ObjectStorageService storage,
                           TtsAudioAssetMapper assetMapper,
                           AIProperties aiProperties,
                           RestClient client,
                           Executor synthesizeExecutor) {
        this.properties = properties;
        this.concurrencyPolicy = concurrencyPolicy;
        this.storage = storage;
        this.assetMapper = assetMapper;
        this.aiProperties = aiProperties;
        this.client = client;
        this.synthesizeExecutor = synthesizeExecutor;
        this.synthesizePool = null;
    }

    /**
     * 生产构造：按配置建 RestClient 与有界合成线程池。
     *
     * <p>线程池是**有界**的（{@code synthesize-parallelism}）：上游按 QPS 限流，
     * 7 段全并发会被拒绝，而并发 3 已能把串行 26 秒压到 10 秒左右。
     * 队列固定 32、拒绝策略用调用方执行（等于退化成串行），避免合成请求被静默丢弃。
     */
    @Autowired
    public SpeechSynthesisService(SpeechProperties properties,
                                  AiConcurrencyPolicy concurrencyPolicy,
                                  ObjectStorageService storage,
                                  TtsAudioAssetMapper assetMapper,
                                  AIProperties aiProperties) {
        this.properties = properties;
        this.concurrencyPolicy = concurrencyPolicy;
        this.storage = storage;
        this.assetMapper = assetMapper;
        this.aiProperties = aiProperties;
        this.client = RestClient.builder().baseUrl(properties.getTts().getNativeBaseUrl()).build();
        int parallelism = Math.max(1, properties.getTts().getSynthesizeParallelism());
        AtomicInteger seq = new AtomicInteger();
        this.synthesizePool = new ThreadPoolExecutor(parallelism, parallelism, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(32),
                r -> {
                    Thread t = new Thread(r, "tts-synth-" + seq.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.CallerRunsPolicy());
        this.synthesizePool.allowCoreThreadTimeOut(true);
        this.synthesizeExecutor = this.synthesizePool;
    }

    /** 应用关闭时回收合成线程池（不阻塞启动/关闭流程）。 */
    @PreDestroy
    void shutdown() {
        if (synthesizePool != null) {
            synthesizePool.shutdown();
        }
    }

    /**
     * 合成（或命中缓存）一条回答的播报音频。
     *
     * <h2>为什么返回多段</h2>
     * 整条回答合成成一整段音频会同时踩三个坑：文件几十 MB、下载容易超时、
     * 长音频在小程序里播到一半会中断。所以文本先被
     * {@link com.threadfit.glucopilot.ai.business.speech.support.SpeechTextSegmenter} 切成
     * 首段 ≤{@code first-segment-chars}、其余 ≤{@code segment-chars} 的小段，每段独立走
     * 「缓存 → 占位 → 合成 → 存对象」，返回给前端顺序连播；某一段失败也只影响那一段。
     *
     * <h2>并发与限流</h2>
     * 多段用 {@code synthesize-parallelism} 路并发合成（串行 7 段要 26 秒，并发 3 约 10 秒）。
     * 限流仍按「请求」计一次：先确认至少有一段未命中，再整体扣一次额度，随后各段不再重复扣。
     *
     * @param userId  当前用户，用于限流与额度
     * @param request 待播报文本与可选音色
     * @return 段列表 + 兼容用的首段信息 + 总字符数 + 是否全部命中缓存
     */
    public SpeechDtos.SynthesisResult synthesize(long userId, SpeechDtos.SynthesisRequest request) {
        SpeechProperties.Tts tts = properties.getTts();
        requireConfigured(tts);

        String voice = resolveVoice(tts, request.voice());
        String model = tts.getModel();
        String format = tts.getFormat();
        String text = SpeechTextSanitizer.clean(request.text(), tts.getMaxChars());
        if (text.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "这段回答里没有可播报的文字");
        }
        List<String> pieces = SpeechTextSegmenter.split(text,
                tts.getFirstSegmentChars(), tts.getSegmentChars());
        if (pieces.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "这段回答里没有可播报的文字");
        }

        // 先看清哪些段真的缺失：只要有一段没就绪，这次请求整体扣一次额度（不是每段扣一次）
        if (pieces.stream().anyMatch(piece -> !ready(assetKey(piece, voice, model, format)))) {
            concurrencyPolicy.checkSynthesisLimits(userId, tts.getMaxPerMinute(), tts.getMaxPerDay());
        }

        List<CompletableFuture<SegmentOutcome>> futures = new ArrayList<>(pieces.size());
        for (int i = 0; i < pieces.size(); i++) {
            String piece = pieces.get(i);
            int segNo = i;
            futures.add(CompletableFuture.supplyAsync(
                    () -> synthesizeSegment(userId, piece, voice, model, format, false, segNo,
                            pieces.size()), synthesizeExecutor));
        }

        List<SpeechDtos.SynthesisSegment> segments = new ArrayList<>(pieces.size());
        boolean allCached = true;
        for (int i = 0; i < futures.size(); i++) {
            SegmentOutcome outcome;
            try {
                outcome = futures.get(i).join();
            } catch (CompletionException e) {
                // 任意一段失败就整体失败：已发出的合成不取消（钱已花，缓存留着下次直接命中）
                futures.forEach(f -> f.cancel(true));
                throw unwrap(e);
            }
            if (!outcome.cached()) {
                allCached = false;
            }
            segments.add(new SpeechDtos.SynthesisSegment(outcome.assetKey(),
                    FileVos.SPEECH_AUDIO_PATH.replace("{assetKey}", outcome.assetKey()),
                    pieces.get(i).length()));
        }
        SpeechDtos.SynthesisSegment first = segments.get(0);
        return new SpeechDtos.SynthesisResult(first.assetKey(), first.audioUrl(), text.length(),
                allCached, segments);
    }

    /**
     * 拆掉 {@link CompletionException} 外壳，把业务异常原样抛给调用方。
     *
     * <p>不拆的话 {@code 429/503} 会被包成 {@code CompletionException}，
     * 全局异常处理只能看到 500，"语音太频繁"就丢了。
     *
     * @param e 并发包装后的异常
     * @return 原始运行时异常；cause 不是运行时异常时返回包装本身
     */
    private static RuntimeException unwrap(CompletionException e) {
        Throwable cause = e.getCause();
        return cause instanceof RuntimeException runtime ? runtime : e;
    }

    /**
     * 判断某段是否已有可用音频。
     *
     * <p>用于「本次请求到底要不要扣额度」：只要有一段没就绪就得扣一次，
     * 全命中则不扣（重复播报不该被次数挡住）。
     *
     * @param assetKey 资产键
     * @return true 表示已就绪、不用合成
     */
    private boolean ready(String assetKey) {
        TtsAudioAsset asset = assetMapper.selectByKey(assetKey);
        return asset != null && isReady(asset);
    }

    /**
     * 合成（或命中缓存）**一段**文本。
     *
     * <p>流程与单段实现一致：查缓存 → 未命中则限流并占位（{@code uk_tta_key} 唯一键单飞）→
     * 别人正在合成则等它就绪 → 否则真正调上游。
     *
     * @param userId      当前用户
     * @param text        本段文本（已清洗、已切分）
     * @param voice       音色编码
     * @param model       模型编码
     * @param format      输出格式
     * @param chargeQuota 本次未命中时是否计入限流/额度（同一请求只有第一段计）
     * @param segNo       本段在整条回答里的序号（从 0 开始）
     * @param segmentCount 整条回答共分几段
     * @return 本段资产键 + 是否命中缓存
     */
    private SegmentOutcome synthesizeSegment(long userId, String text, String voice, String model,
                                             String format, boolean chargeQuota, int segNo,
                                             int segmentCount) {
        SpeechProperties.Tts tts = properties.getTts();
        String assetKey = assetKey(text, voice, model, format);

        // 1. 命中缓存：不再限流（重复播报不应该被"次数"挡住）
        TtsAudioAsset cached = assetMapper.selectByKey(assetKey);
        if (cached != null && isReady(cached)) {
            assetMapper.touchHit(assetKey);
            return new SegmentOutcome(assetKey, true);
        }

        // 2. 未命中：先限流再占位
        if (cached == null) {
            if (chargeQuota) {
                concurrencyPolicy.checkSynthesisLimits(userId, tts.getMaxPerMinute(), tts.getMaxPerDay());
            }
            cached = claim(assetKey, voice, model, text.length(), userId, segNo, segmentCount);
        } else if (cached.getStatus() != null && cached.getStatus() == 2) {
            // 上次失败过：重新占位（CAS 到 0），抢不到说明别人已经抢到了，走等待分支
            if (assetMapper.reclaimFailed(assetKey, userId) == 1) {
                if (chargeQuota) {
                    concurrencyPolicy.checkSynthesisLimits(userId, tts.getMaxPerMinute(), tts.getMaxPerDay());
                }
                cached = assetMapper.selectByKey(assetKey);
            }
        }
        if (cached == null) {
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "语音播报暂时不可用，请稍后再试");
        }
        if (isReady(cached)) {
            assetMapper.touchHit(assetKey);
            return new SegmentOutcome(assetKey, true);
        }
        if (cached.getStatus() != null && cached.getStatus() == 0 && !isMine(cached, userId)) {
            // 别人正在合成同一句：等它就绪，避免重复付费
            TtsAudioAsset ready = awaitReady(assetKey);
            if (ready != null) {
                assetMapper.touchHit(assetKey);
                return new SegmentOutcome(assetKey, true);
            }
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS, "这段语音正在生成，请稍后再试");
        }

        return new SegmentOutcome(generate(assetKey, text, voice, model, format, userId), false);
    }

    /**
     * 一段的合成结果。
     *
     * @param assetKey 资产键
     * @param cached   是否命中缓存
     */
    private record SegmentOutcome(String assetKey, boolean cached) {
    }

    /**
     * 读取音频字节（供单测与内部复用）。
     *
     * @param assetKey 合成返回的资产键
     * @return 音频字节
     */
    public byte[] load(String assetKey) {
        return play(assetKey).bytes();
    }

    /**
     * 读取音频本体与内容类型。
     *
     * @param assetKey 合成返回的资产键
     * @return 音频字节 + MIME 类型；行不存在或未就绪一律 404（不泄露"有这句话但你没权限"）
     */
    public AudioPayload play(String assetKey) {
        if (assetKey == null || !assetKey.matches("[0-9a-f]{64}")) {
            throw new BizException(ErrorCode.NOT_FOUND, "语音不存在或已过期");
        }
        TtsAudioAsset asset = assetMapper.selectByKey(assetKey);
        if (asset == null || !isReady(asset) || asset.getStorageKey() == null
                || asset.getStorageKey().isBlank()) {
            throw new BizException(ErrorCode.NOT_FOUND, "语音不存在或已过期");
        }
        try {
            byte[] bytes = storage.getObject(asset.getStorageKey());
            // 记账：这条音频被真正听了一次（之前漏了，导致 hit_count 恒 0）
            assetMapper.touchHit(assetKey);
            return new AudioPayload(bytes,
                    contentTypeOf(extensionOf(asset.getStorageKey(), properties.getTts().getFormat())));
        } catch (RuntimeException e) {
            // 对象没了（被清理/存储抖动）：把索引标失败，前端重试会重新合成
            assetMapper.markFailed(assetKey, 0L);
            log.warn("语音资产对象缺失，已标失败 asset={} key={}", assetKey, asset.getStorageKey());
            throw new BizException(ErrorCode.NOT_FOUND, "语音不存在或已过期");
        }
    }

    /**
     * 清理过期的音频资产（对象 + 索引行）；由定时任务调用，单次限量避免长事务。
     *
     * <p>顺序是「先删对象、再标行」：反过来的话，标完行就丢了 storage_key，
     * 对象会变成永远没人认领的垃圾（MinIO 不会自己过期）。
     */
    public int purgeExpired(int limit) {
        SpeechProperties.Tts tts = properties.getTts();
        int days = Math.max(1, tts.getCacheDays());
        LocalDateTime cutoff = LocalDateTime.now().minusDays(days);
        java.util.List<TtsAudioAsset> expired = assetMapper.selectExpired(cutoff, Math.max(1, limit));
        if (expired.isEmpty()) {
            return 0;
        }
        int purged = 0;
        for (TtsAudioAsset asset : expired) {
            try {
                if (asset.getStorageKey() != null && !asset.getStorageKey().isBlank()) {
                    storage.deleteObject(asset.getStorageKey());
                }
                purged += assetMapper.markExpired(asset.getId());
            } catch (RuntimeException e) {
                // 单个对象删不掉不该拖住整批：下一轮还会捞到它（行没标删）
                log.warn("清理语音资产失败 id={} key={} err={}",
                        asset.getId(), asset.getStorageKey(), e.toString());
            }
        }
        log.info("语音播报清理 {} 条过期资产（保留 {} 天）", purged, days);
        return purged;
    }

    /**
     * 真正的合成：占位行由调用方保证是"我的且生成中"。
     *
     * @param assetKey 资产键（占位行主键）
     * @param text     本段文本
     * @param voice    音色编码
     * @param model    模型编码
     * @param format   输出格式
     * @param userId   当前用户（写 updated_by）
     * @return 资产键
     */
    private String generate(String assetKey, String text, String voice,
                            String model, String format, long userId) {
        try {
            Audio audio = synthesizeAudio(text, voice, model, format);
            String storageKey = storageKey(assetKey, audio.extension());
            storage.putObject(storageKey, audio.bytes(), audio.contentType());
            assetMapper.markReady(assetKey, storageKey, userId);
            log.info("语音播报合成完成 asset={} chars={} bytes={} type={}",
                    assetKey, text.length(), audio.bytes().length, audio.contentType());
            return assetKey;
        } catch (RuntimeException e) {
            assetMapper.markFailed(assetKey, userId);
            log.warn("语音播报合成失败 asset={} chars={} err={}", assetKey, text.length(), e.toString());
            throw e;
        }
    }

    /**
     * 调百炼**原生** TTS 接口，并把音频本体取回来。
     *
     * <h2>为什么不是 OpenAI 兼容的 {@code POST /audio/speech}</h2>
     * 实测 {@code POST https://dashscope.aliyuncs.com/compatible-mode/v1/audio/speech} 返回 404——
     * 兼容层只做了 chat，没有 TTS。
     *
     * <h2>为什么走 {@code /api/v1/services/audio/tts/SpeechSynthesizer}</h2>
     * 这是 Qwen-Audio-TTS 的专用端点，`input.format` 才真的生效（默认 mp3，实测体积只有 wav 的 1/8），
     * 还支持 {@code rate}（语速）与 {@code enable_markdown_filter}。早期的
     * {@code /api/v1/services/aigc/multimodal-generation/generation} 只回 wav、语速不可调。
     *
     * <h2>为什么要两次请求</h2>
     * 原生接口把音频放在对象存储的临时地址里回传（{@code output.audio.url}，24 小时过期），
     * 不是响应体里的字节流；所以要再 GET 一次那一个地址，取到本体后存进我们自己的桶。
     * {@code output.audio.data}（base64）在流式/内联模式才有，作为兜底一起支持。
     *
     * <p>包级可见是为了让测试用 spy 直接替换掉网络调用，不必搭 MockWebServer。
     *
     * @param text   已清洗、已切分的播报文本
     * @param voice  音色编码（如 longanhuan_v3.1）
     * @param model  TTS 模型编码（如 qwen-audio-3.1-tts-flash）
     * @param format 输出格式（mp3/wav/pcm/opus）
     * @return 音频本体 + 扩展名 + 内容类型
     */
    Audio synthesizeAudio(String text, String voice, String model, String format) {
        SpeechProperties.Tts tts = properties.getTts();
        Map<String, Object> input = new java.util.LinkedHashMap<>();
        input.put("text", text);
        input.put("voice", voice);
        input.put("format", format);
        input.put("sample_rate", tts.getSampleRate());
        input.put("rate", tts.getRate());
        input.put("enable_markdown_filter", tts.isMarkdownFilter());
        Map<String, Object> body = Map.of("model", model, "input", input);
        try {
            String raw = client.post()
                    .uri(properties.getTts().getNativePath())
                    .header("Authorization", "Bearer " + apiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            JsonNode audio = audioNode(raw);
            byte[] bytes = download(audio);
            String url = audio.path("url").asText("");
            String extension = extensionOf(url, format);
            return new Audio(bytes, extension, contentTypeOf(extension));
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == 429) {
                throw new BizException(ErrorCode.TOO_MANY_REQUESTS, "语音播报排队中，请稍后再试");
            }
            if (status >= 500) {
                throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "语音服务暂时不可用，请稍后再试");
            }
            log.warn("语音合成上游拒绝 status={} body={}", status, abbreviate(e.getResponseBodyAsString()));
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "语音合成失败，请稍后再试");
        } catch (org.springframework.web.client.ResourceAccessException e) {
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "语音服务连接超时，请稍后再试");
        }
    }

    /**
     * 从原生响应里取出 {@code output.audio} 节点。
     *
     * @param raw 响应体（可能是 null 或非 JSON）
     * @return audio 节点（非空，字段可能为空串）
     */
    private static JsonNode audioNode(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "语音合成失败，请稍后再试");
        }
        JsonNode root;
        try {
            root = JSON.readTree(raw);
        } catch (Exception e) {
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "语音合成失败，请稍后再试");
        }
        JsonNode audio = root.path("output").path("audio");
        if (audio.isMissingNode() || audio.isNull()) {
            // 上游把错误写在 code/message 里时同样走这里：对用户统一「稍后再试」
            log.warn("语音合成响应缺少 output.audio body={}", abbreviate(raw));
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "语音合成失败，请稍后再试");
        }
        return audio;
    }

    /**
     * 取音频字节：优先下载 {@code url}，其次解 base64 的 {@code data}。
     *
     * @param audio 上游的 audio 节点
     * @return 音频字节（≥512 字节，否则视为失败）
     */
    private byte[] download(JsonNode audio) {
        String url = audio.path("url").asText("");
        byte[] bytes;
        if (!url.isBlank()) {
            try {
                // 必须用 URI.create 而不是 uri(String)：String 形态会走模板展开并重新编码查询串，
                // 而 OSS 预签名地址里的 Signature 是**对原样查询串**签的，重新编码就会 403 SignatureDoesNotMatch。
                bytes = client.get().uri(java.net.URI.create(url)).retrieve().body(byte[].class);
            } catch (RuntimeException e) {
                log.warn("语音下载失败 url={} err={}", abbreviate(url), e.toString());
                throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "语音服务暂时不可用，请稍后再试");
            }
        } else {
            String data = audio.path("data").asText("");
            bytes = data.isBlank() ? null : decodeBase64(data);
        }
        if (bytes == null || bytes.length < 512) {
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "语音服务没有返回音频，请稍后再试");
        }
        return bytes;
    }

    /**
     * base64 解码；失败按「上游没给音频」处理，不把解码异常抛给用户。
     *
     * @param data base64 文本
     * @return 字节；解码失败返回 null
     */
    private static byte[] decodeBase64(String data) {
        try {
            return Base64.getDecoder().decode(data);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * 从下载地址推断扩展名（如 {@code .wav}）。
     *
     * @param url    上游回传的临时地址，可为空
     * @param format 配置的期望格式，作为兜底
     * @return 小写扩展名，不带点
     */
    static String extensionOf(String url, String format) {
        String fallback = format == null || format.isBlank() ? "mp3" : format.trim().toLowerCase();
        if (url == null || url.isBlank()) {
            return fallback;
        }
        String path = url;
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        int dot = path.lastIndexOf('.');
        if (dot < 0 || dot == path.length() - 1) {
            return fallback;
        }
        String ext = path.substring(dot + 1).toLowerCase();
        return ext.matches("[a-z0-9]{2,5}") ? ext : fallback;
    }

    /**
     * 扩展名 → 内容类型：小程序与浏览器都按 Content-Type 决定解码方式，写错会"有文件但播不出声"。
     *
     * @param extension 无点扩展名
     * @return 对应的 MIME 类型
     */
    static String contentTypeOf(String extension) {
        return switch (extension == null ? "" : extension.toLowerCase()) {
            case "mp3" -> AUDIO_CONTENT_TYPE;
            case "wav" -> "audio/wav";
            case "m4a" -> "audio/mp4";
            case "ogg" -> "audio/ogg";
            case "aac" -> "audio/aac";
            default -> "application/octet-stream";
        };
    }

    /**
     * 日志里截断长串：上游错误体可能带签名参数，整段打出来又长又泄露。
     *
     * @param text 原始文本
     * @return 最多 200 字符
     */
    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= 200 ? text : text.substring(0, 200) + "…";
    }

    /** 占位：插入 status=0 的行；唯一键冲突说明别人刚抢到，返回 null 让调用方等待。 */
    private TtsAudioAsset claim(String assetKey, String voice, String model, int chars, long userId,
                                int segNo, int segmentCount) {
        TtsAudioAsset asset = new TtsAudioAsset();
        asset.setAssetKey(assetKey);
        asset.setStorageKey("");
        asset.setVoiceCode(voice);
        asset.setModelCode(model);
        asset.setCharCount(chars);
        asset.setSegNo(segNo);
        asset.setSegmentCount(segmentCount);
        asset.setStatus(0);
        asset.setHitCount(0);
        asset.setCreatedBy(userId);
        asset.setUpdatedBy(userId);
        try {
            assetMapper.insert(asset);
            return asset;
        } catch (DuplicateKeyException e) {
            return assetMapper.selectByKey(assetKey);
        }
    }

    /** 轮询等待别人把同一句话合成完。 */
    private TtsAudioAsset awaitReady(String assetKey) {
        for (int i = 0; i < WAIT_ROUNDS; i++) {
            sleep();
            TtsAudioAsset asset = assetMapper.selectByKey(assetKey);
            if (asset != null && isReady(asset)) {
                return asset;
            }
            if (asset == null || (asset.getStatus() != null && asset.getStatus() == 2)) {
                return null;
            }
        }
        return null;
    }

    private static void sleep() {
        try {
            Thread.sleep(WAIT_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean isReady(TtsAudioAsset asset) {
        return asset.getStatus() != null && asset.getStatus() == 1
                && asset.getStorageKey() != null && !asset.getStorageKey().isBlank();
    }

    private static boolean isMine(TtsAudioAsset asset, long userId) {
        return asset.getCreatedBy() != null && asset.getCreatedBy() == userId;
    }

    private void requireConfigured(SpeechProperties.Tts tts) {
        if (!properties.isEnabled() || !tts.isEnabled()) {
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "语音播报已关闭");
        }
        if (apiKey().isBlank()) {
            throw new BizException(ErrorCode.SERVICE_UNAVAILABLE, "语音播报尚未配置密钥");
        }
    }

    /**
     * 有效密钥：{@code ai.speech.api-key} → 回落 {@code ai.vision.api-key}。
     *
     * <p>识别与播报是同一个百炼账号、同一把密钥（多模态/视觉那一路通常已经配好了），
     * 所以播报必须能复用视觉密钥；否则会出现「识别能用、播报报未配置密钥」的割裂。
     * 含未解析占位符（{@code ${...}}）同样当作未配置，避免把字面量发给上游。
     *
     * @return 去掉首尾空白的可用密钥；没有可用密钥时返回空串（调用方据此拒绝）
     */
    private String apiKey() {
        String key = usable(properties.getApiKey());
        if (!key.isEmpty()) {
            return key;
        }
        AIProperties.VisionProperties vision = aiProperties == null ? null : aiProperties.getVision();
        return usable(vision == null ? null : vision.getApiKey());
    }

    /**
     * 判断一段配置值是不是「真的配了」：空白与未解析的占位符都算没配。
     *
     * @param raw 原始配置值，可能为 null
     * @return 可用的密钥；不可用时返回空串
     */
    private static String usable(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim();
        return trimmed.contains("${") ? "" : trimmed;
    }

    private String resolveVoice(SpeechProperties.Tts tts, String requested) {
        String voice = requested == null ? "" : requested.trim();
        return voice.isEmpty() ? tts.getVoice() : voice;
    }

    private static String storageKey(String assetKey, String format) {
        YearMonth month = YearMonth.now();
        return "tts/" + month.getYear() + "/" + String.format("%02d", month.getMonthValue())
                + "/" + assetKey + "." + format;
    }

    /** 资产键 = sha256(文本|音色|模型|格式)；任何一项变化都是新资产。 */
    static String assetKey(String text, String voice, String model, String format) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((text + "|" + voice + "|" + model + "|" + format)
                    .getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 缺少 SHA-256", e);
        }
    }
}
