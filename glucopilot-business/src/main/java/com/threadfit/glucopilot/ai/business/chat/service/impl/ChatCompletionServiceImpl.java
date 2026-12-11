package com.threadfit.glucopilot.ai.business.chat.service.impl;

import com.threadfit.glucopilot.ai.business.chat.dto.ChatDtos;
import com.threadfit.glucopilot.ai.business.chat.entity.ChatMessage;
import com.threadfit.glucopilot.ai.business.chat.entity.ChatSession;
import com.threadfit.glucopilot.ai.business.chat.mapper.ChatMessageMapper;
import com.threadfit.glucopilot.ai.client.AiChatClientRegistry;
import com.threadfit.glucopilot.ai.model.runtime.ModelCallUsage;
import com.threadfit.glucopilot.ai.model.runtime.UsageProbe;
import com.threadfit.glucopilot.ai.scene.SceneCode;
import com.threadfit.glucopilot.ai.support.lock.AiConcurrencyPolicy;
import com.threadfit.glucopilot.ai.business.chat.support.EnglishPreambleGuard;
import com.threadfit.glucopilot.ai.business.chat.support.OwnedMediaResolver;
import com.threadfit.glucopilot.ai.business.chat.dto.ChatContextShard;
import com.threadfit.glucopilot.ai.advisor.ChatMemoryAdvisorParams;
import com.threadfit.glucopilot.ai.memory.service.ChatSummaryService;
import com.threadfit.glucopilot.ai.support.TokenEstimator;
import com.threadfit.glucopilot.ai.memory.service.UserChatMemoryService;
import com.threadfit.glucopilot.ai.prompt.service.AiPromptTemplateService;
import com.threadfit.glucopilot.ai.tool.runtime.AiToolContext;
import com.threadfit.glucopilot.ai.tool.runtime.AiToolRegistry;
import com.threadfit.glucopilot.ai.vision.VisionAnalyzer;
import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.enums.CodeEnum;
import com.threadfit.glucopilot.common.enums.CodeEnum.MediaBizType;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.common.util.JsonUtils;
import com.threadfit.glucopilot.file.entity.MediaFile;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import com.threadfit.glucopilot.ai.support.AiCallContext;
import com.threadfit.glucopilot.ai.business.chat.service.ChatCompletionService;
import com.threadfit.glucopilot.ai.business.chat.service.ChatContextRecorder;
import com.threadfit.glucopilot.ai.business.chat.service.ChatMessageService;
import com.threadfit.glucopilot.ai.business.chat.service.ChatSessionService;

/**
 * AI 流式补全（对应接口 2.25）。
 * <p>
 * 返回 {@code Flux<ServerSentEvent<byte[]>>}，由 Spring MVC 的 {@code ReactiveTypeHandler}
 * 负责 HTTP 侧的 SSE 写出（内部即 {@code SseEmitterSubscriber} + {@code SseEmitter}），
 * 因此本类不再手写 emitter、超时、发送与取消：
 * <ul>
 *   <li>客户端断开或请求超时 → 框架取消订阅 → {@code concatWith(done)} 里的落库<b>不会执行</b>，
 *       「取消/超时轮次不落库」由结构保证，而不是靠几处 dispose 兜住；</li>
 *   <li>超时时间由 {@code spring.mvc.async.request-timeout} 统一配置（原先写在 {@code new SseEmitter(60s)}）；</li>
 *   <li>发送失败、连接异常由框架处理，不再需要 {@code sendFailed} 标记。</li>
 * </ul>
 * <p>
 * <b>为什么载荷是 UTF-8 原始字节（{@code ServerSentEvent<byte[]>}）而不是 POJO / String：</b>
 * MVC 的 {@code adapt()} 把 {@code ServerSentEvent} 转成
 * {@code SseEmitter.event().name(...).data(payload)}，这个 {@code data(payload)} <b>不带 media type</b>，
 * 于是框架会按响应类型 {@code text/event-stream} 找 HttpMessageConverter：
 * <ul>
 *   <li>POJO：Jackson 只支持 {@code application/json}，序列化会失败；</li>
 *   <li>String：落到 {@code StringHttpMessageConverter}，charset 取决于响应内容类型，
 *       <b>实测中文会被写成 {@code ?}</b>（观察到 {@code data:{"delta":"??"}}）；</li>
 *   <li>byte[]：{@code ByteArrayHttpMessageConverter} 支持 {@code * /*} 且原样输出字节，
 *       完全不经过 charset 判断——所以这里发 UTF-8 字节，字节与原先
 *       {@code SseEmitter + MediaType.APPLICATION_JSON} 的产物一致。</li>
 * </ul>
 * <p>
 * <b>事件协议不变</b>：{@code delta} / {@code done} / {@code error}，{@code done} 必带完整正文；
 * 开流前的校验失败仍抛异常，由 GlobalExceptionHandler 返回统一 JSON（HTTP 4xx）。
 * <p>
 * <b>一处有意的退化</b>：原实现先发一个 {@code :connected} 注释行把响应头刷出去，本形态下发不了——
 * {@code ServerSentEvent} 的纯注释会走到 {@code .data(null)}，实测不可行。因此开流的第一个字节
 * 改为第一个 {@code delta} 到达时（首字约 2~3s）。前端不依赖该注释行（{@code utils/sse.js}
 * 明确跳过注释行，页面另有「正在思考…」占位），故对客户端无影响。
 * <p>
 * <b>图片轮次（msg_type=2）走两阶段，纯文本轮次不受影响：</b>
 * <ol>
 *   <li><b>阶段 1</b>（{@link VisionAnalyzer}，非流式）：视觉模型看图 → 客观描述。
 *       提示词要求「只描述、不回答」，因为它的产物是中间产物；</li>
 *   <li><b>阶段 2</b>（本类，流式）：把该描述作为本轮用户消息交给文本模型组织回答，
 *       复用 {@link SceneCode#CHAT} 的 client、提示词与全部 Advisor 链。</li>
 * </ol>
 * 这么拆的理由是职责不混：视觉模型只管识别，合规红线/会话上下文/人设统一留在文本链路上。
 * 附带收益是一次视觉调用同时服务两件事——描述既进阶段 2 的上下文，也回填
 * {@code chat_message.media_caption} 让图片进入会话记忆。
 * <p>
 * <b>阶段 1 是同步执行的，代价与取舍：</b>它必须在开流前完成，因此会占用请求线程约 1~3 秒，
 * 且客户端首个 {@code delta} 的到达时间 = 视觉调用 + 文本首字（合计约 4~6 秒，原先约 2~3 秒）。
 * 换来的是错误语义更干净：视觉阶段失败会在<b>开流前</b>抛异常，客户端拿到的是统一 JSON 错误响应，
 * 而不是流到一半再收到 {@code error} 事件。另一个已知代价是：客户端在阶段 1 期间断开时，
 * 这次视觉调用已经花掉了（但因为没订阅，仍不会落库）。
 * <p>
 * <b>回答开头的英文铺垫：靠 {@link EnglishPreambleGuard} 清理，不靠"丢弃工具轮的文本"。</b>
 * <p>
 * 现象：开启工具调用后，回答最前面常多一句"我先查一下……"式的说明句，<b>有时是英文</b>
 * （实测 {@code "I'll check your monthly glucose stats.本月（10 月）血糖情况分析如下"}），
 * 而系统提示词里已经明确禁止英文开头却拦不住。
 * <p>
 * <b>真实流结构（chunk 级日志实测，与直觉不同，值得记住）：</b>
 * <ul>
 *   <li>工具轮的增量正文是<b>空的</b>——工具调用请求本身不产生用户可见文本；</li>
 *   <li>{@code tool_calls} 这个结束原因<b>不会传到业务代码</b>，被 {@code ToolCallingAdvisor}
 *       内部消化掉了；每个 chunk 的 {@code getToolCalls()} 也都是空的；</li>
 *   <li>整条流<b>只有最后一个</b> chunk 带 {@code finish=STOP}。</li>
 * </ul>
 * 也就是说流里<b>不存在</b>"工具轮边界"可用来切掉那句铺垫——它属于最终答案自己这一轮的开头。
 * （曾按"丢弃工具轮文本"实现过一版，因为建立在错误的流模型上而从未生效，已移除。）
 * <p>
 * 所以处理点在<b>正文组装完成后</b>：{@code done.contentText} 与落库正文都经过
 * {@link EnglishPreambleGuard}。前端收到 {@code done} 时用 {@code contentText} 整体替换气泡内容
 * （{@code pages/voice/voice.js} 的 {@code finishRound}），因此最终呈现与下一轮会话记忆都是干净的；
 * 代价是流式过程中仍会短暂闪出那句英文。中文铺垫则保留——"我先查一下"读起来是自然的。
 * <p>
 * 顺带记下另一个被实测否定的设想：曾考虑"缓冲增量、发现是铺垫就不下发"，
 * 但那需要压住增量直到出现中文，会把<b>每一轮</b>的首字延迟都推后（首字已有 2~3 秒），
 * 不值得为偶发的铺垫付这个代价。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChatCompletionServiceImpl implements ChatCompletionService {

    /** 单条回复落库上限，防异常长文撑爆 TEXT */
    private static final int MAX_REPLY_CHARS = 20_000;

    /** {@code chat_session.media_caption} 是 VARCHAR(1024)，超长在严格模式下会直接抛错，先截断。 */
    private static final int MAX_CAPTION_CHARS = 1024;

    /** 单飞 key 前缀；key 用用户消息 id（全局唯一），因此不需要再拼 sessionId。 */
    /**
     * 固定开销里"消息骨架 + 工具调用协议"的粗略常量（② 期）。
     * <p>
     * 系统提示词与工具定义之外的额外开销：每条消息的 role 标记、工具调用的 JSON 包装等。
     * 取一个偏小的常量即可——它只用于让预算估算别太乐观，具体误差由校准环节吸收。
     */
    private static final int FIXED_OVERHEAD_MESSAGE_SKELETON = 64;

    /** 固定开销估算的缓存（按提示词指纹失效），volatile：多个请求线程会读。 */
    private volatile int fixedOverheadCache;

    private volatile int fixedOverheadFingerprint = Integer.MIN_VALUE;

    private final AiChatClientRegistry chatClientRegistry;
    private final ChatMessageMapper chatMessageMapper;
    private final ChatSessionService chatSessionService;
    private final ChatMessageService chatMessageService;
    private final OwnedMediaResolver ownedMediaResolver;
    private final VisionAnalyzer visionAnalyzer;
    private final EnglishPreambleGuard englishPreambleGuard;
    private final AiConcurrencyPolicy concurrency;
    private final JsonUtils jsonUtils;
    /** ② 期：固定开销估算要用它（系统提示词），校准要用它（估算 token）。 */
    private final AiPromptTemplateService promptTemplateService;
    /** ② 期：工具定义本身也吃 token，估算固定开销时要把工具名与描述算进去。 */
    private final AiToolRegistry toolRegistry;
    private final TokenEstimator tokenEstimator;
    /** ② 期：本轮落库后按需触发异步摘要。 */
    private final ChatSummaryService chatSummaryService;
    /** ③ 期：长期记忆（显式指令时抽取）。 */
    private final UserChatMemoryService userChatMemoryService;
    /** ③ 期：本轮 prompt 的分片元数据（落库后回填 assistant_msg_id 再写 chat_context）。 */
    private final ChatContextRecorder chatContextRecorder;

    @Override
    public Flux<ServerSentEvent<byte[]>> complete(Long userId, Long sessionId, ChatDtos.CompletionRequest request) {
        // 同步校验：这些异常在返回 Flux 之前抛出，客户端拿到的仍是标准 JSON 错误响应
        // 归属 + 状态：已结束/已归档的会话不能再往里写（否则消息进了老会话、/current 却指着新会话）
        chatSessionService.requireActive(userId, sessionId);
        ChatMessage target = resolveTargetMessage(sessionId, request.getReplyToMsgId());

        // 幂等：本轮已生成过回复则重放 done，既避免重复扣费，也避免前端重试拿到两条助手消息。
        // ⚠️ 必须排在阶段 1 之前：视觉识别是一次又慢又花钱的外部调用，
        //    幂等判断放在它前面，才能保证「重复请求/前端重试」不会重复触发一次图片识别。
        ChatMessage generated = chatMessageMapper.selectAssistantReply(sessionId, target.getId());
        if (generated != null) {
            log.debug("本轮已生成过回复，重放 done sessionId={} replyToMsgId={}", sessionId, target.getId());
            return Flux.just(doneEvent(generated));
        }

        // 三道闸门的顺序是有讲究的：先"是不是发太勤"（最便宜、纯计数），再"今天额度用完没有"，
        // 最后才抢"这条消息的生成权"与"并发流"——抢到的租约如果因为后面的闸门被拒，还要手工还回去，
        // 越靠后的闸门越贵，所以尽量把便宜的判断放前面。
        concurrency.checkRate(userId);
        concurrency.checkDailyQuota(userId);

        // 单飞：同一条用户消息同时只允许一次生成。
        // 位置很关键——必须在**调用模型之前**：助手消息的客户端幂等键要到 INSERT 时才暴露冲突，
        // 而 INSERT 在模型调用之后，那时钱已经花了（实测两个并发请求 prompt_tokens 5855 + 5940）。
        String roundToken = concurrency.acquireRound(target.getId());
        String streamToken = concurrency.acquireStream(sessionId);
        Flux<ServerSentEvent<byte[]>> stream;
        try {
            stream = startStream(userId, sessionId, target, roundToken);
        } catch (RuntimeException e) {
            // 同步阶段（图片轮次的视觉识别、请求组装）抛错时 Flux 还没返回，
            // doFinally 还没挂上——不在这里释放就会永久占位
            concurrency.releaseRound(target.getId(), roundToken);
            concurrency.releaseStream(sessionId, streamToken);
            throw e;
        }
        // 兜底：客户端中途取消、上游报错等没走到 done 事件的情况靠这里释放
        // （按令牌释放，以免删掉下一轮刚拿到的锁）
        return stream.doFinally(signal -> {
            concurrency.releaseRound(target.getId(), roundToken);
            concurrency.releaseStream(sessionId, streamToken);
        });
    }

    /**
     * 真正开流：组装请求、发起流式调用、接上收尾落库。
     * <p>
     * 与 {@link #complete} 拆开，是为了让"获得执行权 → 可能同步失败的准备工作 → 挂释放回调"
     * 这段控制流写得清楚：同步阶段失败要就地释放，异步阶段失败由 {@code doFinally} 释放。
     *
     * @param roundToken 本次持有的令牌，done 事件发出前按令牌释放
     */
    private Flux<ServerSentEvent<byte[]>> startStream(Long userId, Long sessionId, ChatMessage target,
                                                      String roundToken) {
        // 文本轮次取用户原话；图片轮次先跑阶段 1 拿到客观描述，再交给文本模型组织回答。
        TurnInput input = resolveTurnInput(userId, target);

        StreamState state = new StreamState();
        long startNanos = System.nanoTime();

        // 会话历史由 ChatMemory 注入：这里只传「本轮用户消息 + 会话 ID」。
        // 图片轮次同样走 textClient()——两阶段里的阶段 2 就是一次普通文本对话。
        //
        // toolContext 用**可变** HashMap（不是 Map.of）：工具调用元数据（B3）的计数器要放在
        // 这份"每轮一个"的上下文里（见 AiToolContext.CALL_COUNTER），不可变 map 放不进去。
        Map<String, Object> toolContext = new HashMap<>();
        toolContext.put(AiToolContext.USER_ID, userId);
        toolContext.put(AiToolContext.SESSION_ID, sessionId);
        toolContext.put(AiToolContext.USER_MSG_ID, target.getId());
        // 单飞键就是 chat-round:<userMsgId>，工具元数据与日志用同一个键，排障时能直接对上
        toolContext.put(AiToolContext.CALL_COUNTER, new AtomicInteger());

        // 场景提示词在请求级注入（不再由 advisor 注入）：一次请求只读一次，
        // 注入用的文本与下面估算固定开销用的是同一份，
        // 避免在提示词 TTL 刷新的边界上「发出去的」与「按它估算的」取到两个版本。
        String systemPrompt = promptTemplateService.systemPrompt(SceneCode.CHAT);

        // ② 期：记忆装配要按 token 预算裁剪，因此需要"固定开销"与"估算回写槽"。
        // 两者都通过 advisor 参数传进去（Advisor 回调不在请求线程上，只能这样传）。
        int fixedOverhead = estimateFixedOverhead(systemPrompt);
        AtomicInteger promptEstimate = new AtomicInteger();
        // 摘要门的水位信号：装配阶段算出「待压条数 / 被预算挤掉的条数」，这里给槽位、写回后交给摘要
        AtomicInteger protectedTail = new AtomicInteger();
        AtomicInteger protectedChars = new AtomicInteger();
        AtomicInteger protectedDropped = new AtomicInteger();
        AtomicInteger promptBudget = new AtomicInteger();
        // ③ 期：分片元数据的回传槽（写法同 promptEstimate）——装配阶段算好，落库后才用
        AtomicReference<List<ChatContextShard>> contextShards = new AtomicReference<>(List.of());
        state.contextShards = contextShards;

        ChatClient.ChatClientRequestSpec promptSpec = chatClientRegistry.textClient()
                .prompt()
                // 系统提示词用请求级注入：ChatClient 组装 Prompt 时把它放在消息列表第一条。
                // 拼接历史时仍由 ChatHistoryAssembler 把它从「本轮新增消息」里拆出来、留在最前——
                // 两处各管一半，只改一边就会让提示词落到历史之后（见 AdvisorChainOrderTest）。
                .system(systemPrompt)
                .advisors(advisors -> advisors
                        .param(ChatMemory.CONVERSATION_ID, sessionId.toString())
                        .param(ChatMemoryAdvisorParams.FIXED_OVERHEAD_TOKENS, fixedOverhead)
                        .param(ChatMemoryAdvisorParams.USER_ID, userId)
                        // 预检索审计要把检索行挂到这条用户消息上，否则证据分片查不到来源
                        .param(ChatMemoryAdvisorParams.USER_MESSAGE_ID, target.getId())
                        .param(ChatMemoryAdvisorParams.PROMPT_ESTIMATE, promptEstimate)
                        .param(ChatMemoryAdvisorParams.PROTECTED_TAIL, protectedTail)
                        .param(ChatMemoryAdvisorParams.PROTECTED_CHARS, protectedChars)
                        .param(ChatMemoryAdvisorParams.PROTECTED_DROPPED, protectedDropped)
                        .param(ChatMemoryAdvisorParams.PROMPT_BUDGET, promptBudget)
                        .param(ChatMemoryAdvisorParams.CONTEXT_SHARDS, contextShards))
                // 工具上下文：当前用户身份由服务端注入，模型看不到也伪造不了。
                // 缺了这一步，工具一旦被调用就会因取不到 userId 而失败（见 AiToolContext）。
                .toolContext(toolContext)
                .user(input.promptText());
        if (chatClientRegistry.hasOverrides(SceneCode.CHAT)) {
            promptSpec = promptSpec.options(chatClientRegistry.optionsFor(SceneCode.CHAT));
        }

        // 账单归属：这张表要回答"哪个场景、哪个用户、哪个会话花了多少"。
        // 走 Reactor Context 而不是 ThreadLocal：ChatClient 的流式是**惰性**的（订阅时才进
        // DynamicChatModel.stream），订阅与发射都可能换线程；ThreadLocal 既跟不过去，也会在线程池里
        // 残留上一个请求的归属（实测：用 run 包住"构建 Flux"那一步，CHAT 行 scene_code 是空的；
        // 用 Flux.using 绑订阅又会在终止线程与订阅线程不一致时把上下文漏在订阅线程上）。
        AiCallContext.Call callContext = new AiCallContext.Call(SceneCode.CHAT, userId, sessionId);
        ChatClient.ChatClientRequestSpec streamSpec = promptSpec;
        Flux<ServerSentEvent<byte[]>> deltas = streamSpec.stream().chatResponse()
                .contextWrite(context -> context.put(AiCallContext.CONTEXT_KEY, callContext))
                // 先聚合再过滤：最后一个 chunk 可能只带 usage / 结束原因而正文为空，
                // 若因为「正文为空」提前返回，token 计量就会丢
                .doOnNext(chunk -> aggregate(state, chunk))
                .mapNotNull(this::deltaEvent);

        Mono<ServerSentEvent<byte[]>> done = Mono.fromCallable(() -> {
                    long latencyMs = elapsedMs(startNanos);
                    Integer finishReason = mapFinishReason(state.providerFinishReason);
                    if (finishReason == null) {
                        finishReason = CodeEnum.ChatFinishReason.NORMAL.getCode();
                    }
                    // ② 期：装配器把本轮估算写回了这个槽（同一个对象引用），落库前取回，
                    // 供"用真实 prompt_tokens 校准估算器"使用
                    state.estimatedPromptTokens = promptEstimate.get();
                    ChatMessage saved = persist(userId, sessionId, target, input, state, finishReason, latencyMs);
                    calibrateEstimate(state);
                    log.info("流式补全完成 userId={} sessionId={} assistantMsgId={} latencyMs={} tokens={}/{} 缓存命中={} finish={}",
                            userId, sessionId, saved.getId(), latencyMs,
                            state.usage.promptTokens(), state.usage.completionTokens(),
                            state.usage.cacheHitTokens(), finishReason);
                    // ② 期：本轮已落库 → 把装配阶段算出的水位交给摘要服务决定压不压
                    // （不阻塞、失败只记日志，绝不影响这一轮已经成功的回复）
                    chatSummaryService.maybeSummarizeAsync(userId, sessionId,
                            new ChatSummaryService.SummarySignal(
                                    protectedTail.get(), protectedChars.get(),
                                    protectedDropped.get(), state.estimatedPromptTokens,
                                    promptBudget.get()));
                    // ③ 期：用户显式要求记住时立刻抽一次长期记忆（用户主动表达最可信；其余时机是会话结束时）
                    if (UserChatMemoryService.looksExplicit(input.promptText())) {
                        userChatMemoryService.extractAsync(userId, sessionId, "explicit");
                    }
                    // 释放执行权必须排在 done 事件**发出之前**：doFinally 是"先向下游传播 onComplete、
                    // 再执行回调"，只靠它的话客户端收到 done 立刻重发仍可能被判"正在生成中"
                    // （CI 上稳定暴露过这个竞态，见 ChatCompletionServiceTest.上一轮结束后应允许重新发起）
                    concurrency.releaseRound(target.getId(), roundToken);
                    return doneEvent(saved);
                })
                .subscribeOn(Schedulers.boundedElastic());

        return Flux.concat(deltas, done)
                .onErrorResume(error -> {
                    // 先让 errorEvents 把「部分内容」落库，再放开执行权，最后才把 error 事件交给客户端：
                    // 顺序反了会让重试方在错误行写入前就进来，两轮抢同一个确定性 client_msg_id。
                    Flux<ServerSentEvent<byte[]>> events = errorEvents(userId, sessionId, target, input, state,
                            startNanos, error);
                    concurrency.releaseRound(target.getId(), roundToken);
                    return events;
                });
    }

    // ---------- 事件构造 ----------

    /** SSE: event=delta；空增量返回 null 由 {@code mapNotNull} 过滤（原实现同样是跳过空增量）。 */
    private ServerSentEvent<byte[]> deltaEvent(ChatResponse chunk) {
        if (chunk == null || chunk.getResult() == null || chunk.getResult().getOutput() == null) {
            return null;
        }
        String delta = chunk.getResult().getOutput().getText();
        if (delta == null || delta.isEmpty()) {
            return null;
        }
        return event("delta", ChatDtos.DeltaEvent.builder().delta(delta).build());
    }

    private ServerSentEvent<byte[]> doneEvent(ChatMessage message) {
        return event("done", ChatDtos.DoneEvent.builder()
                .assistantMsgId(message.getId())
                .replyToMsgId(message.getReplyToMsgId())
                .contentText(message.getContentText())
                .finishReason(message.getFinishReason())
                .modelCode(message.getModelCode())
                .promptTokens(message.getPromptTokens())
                .completionTokens(message.getCompletionTokens())
                .latencyMs(message.getLatencyMs() == null ? null : message.getLatencyMs().longValue())
                .build());
    }

    private ServerSentEvent<byte[]> event(String name, Object payload) {
        // 载荷用 UTF-8 原始字节而不是 String：SSE 的 data 分片在框架里是不带 media type 的
        // （SseEmitterSubscriber.adapt() 调用 .data(payload)），交给 StringHttpMessageConverter
        // 时 charset 取决于响应内容类型，实测会把中文写成 '?'。ByteArrayHttpMessageConverter
        // 支持 */* 且原样输出字节，彻底绕开 charset 判断。
        return ServerSentEvent.builder(jsonUtils.toJson(payload).getBytes(StandardCharsets.UTF_8))
                .event(name)
                .build();
    }

    // ---------- 流式处理 ----------

    /**
     * 聚合计量、结束原因与正文。只记状态，不触碰下游——发送由框架负责。
     * <p>
     * 正文<b>逐 chunk 累加</b>，不做轮次划分：实测确认工具轮的增量正文是空的，
     * 切分轮次拿不到任何好处（见类注释里记的真实流结构）。
     * 开头英文铺垫的清理放在正文组装完成之后，由 {@link EnglishPreambleGuard} 负责。
     */
    private static void aggregate(StreamState state, ChatResponse chunk) {
        if (chunk == null) {
            return;
        }
        ChatResponseMetadata metadata = chunk.getMetadata();
        if (metadata != null) {
            // 用 hasText 而不是 != null：测试/框架默认元数据里的 model 是空串，
            // 若直接采信会把空模型名落进 chat_message.model_code
            if (StringUtils.hasText(metadata.getModel())) {
                state.modelCode = metadata.getModel();
            }
            Usage usage = metadata.getUsage();
            if (usage != null) {
                // 一次性探针：确认框架的 getCacheReadInputTokens() 到底有没有值
                // （OpenAI 兼容 + DeepSeek 底座这两套字段名谁都不一定认领，见 UsageProbe 注释）
                UsageProbe.logOnce(usage);
                state.usage = state.usage.merge(ModelCallUsage.from(usage));
            }
        }
        Generation generation = chunk.getResult();
        if (generation == null) {
            return;
        }
        if (generation.getMetadata() != null && generation.getMetadata().getFinishReason() != null) {
            state.providerFinishReason = generation.getMetadata().getFinishReason();
        }
        if (generation.getOutput() == null) {
            return;
        }
        String delta = generation.getOutput().getText();
        if (delta != null && !delta.isEmpty()) {
            state.text.append(delta);
        }
    }

    /**
     * 上游报错：已有内容则落库并标 4（错误），再发 {@code error} 事件。
     * <p>
     * 这里的落库<b>不能</b>把 error 事件带崩：落库失败只能记日志，客户端仍需要拿到可重试的信号。
     */
    private Flux<ServerSentEvent<byte[]>> errorEvents(Long userId, Long sessionId, ChatMessage target, TurnInput input,
                                                     StreamState state, long startNanos, Throwable error) {
        long latencyMs = elapsedMs(startNanos);
        log.error("流式补全失败 userId={} sessionId={} 已生成 {} 字", userId, sessionId, state.text.length(), error);
        if (!state.persisted && state.text.length() > 0) {
            try {
                persist(userId, sessionId, target, input, state, CodeEnum.ChatFinishReason.ERROR.getCode(), latencyMs);
            } catch (RuntimeException persistError) {
                log.error("失败轮次的部分内容落库失败 userId={} sessionId={}", userId, sessionId, persistError);
            }
        }
        // 图片摘要与「回复是否成功」无关：用户确实发过这张图，摘要值得留住，否则下一轮模型又不记得。
        // 若走的是上面的 persist，摘要已经写过，这里的重复调用会被 SQL 的 media_caption IS NULL 挡掉。
        writeBackCaption(target, input);
        return Flux.just(event("error", ChatDtos.ErrorEvent.builder()
                .code(ErrorCode.INTERNAL_ERROR.getCode())
                .message("AI 服务暂时不可用，请稍后重试")
                .build()));
    }

    private ChatMessage persist(Long userId, Long sessionId, ChatMessage target, TurnInput input, StreamState state,
                                Integer finishReason, long latencyMs) {
        // 先置位再写库：若写库自身失败，错误分支不应再写一次（避免同一轮落出两行）
        state.persisted = true;
        ChatMessage saved = chatMessageService.appendAssistantMessage(
                userId,
                sessionId,
                target.getId(),
                truncate(englishPreambleGuard.apply(state.text.toString())),
                StringUtils.hasText(state.modelCode) ? state.modelCode : chatClientRegistry.modelCode(SceneCode.CHAT),
                state.usage,
                finishReason,
                (int) Math.min(latencyMs, Integer.MAX_VALUE));
        writeBackCaption(target, input);
        // ③ 期：助手消息落库之后才写分片元数据——assistant_msg_id 只能在这里拿到
        recordContext(userId, sessionId, target, saved, state);
        return saved;
    }

    /**
     * 把本轮的分片元数据写进 {@code chat_context}（③ 期）。
     * <p>
     * 放在 {@link #persist} 而不是 {@code done} 事件构造处：错误分支（上游报错但已有内容）
     * 同样会走 persist，那一轮的分片同样值得记——"为什么这一轮又慢又贵还失败了"正是最想复盘的场景。
     * <p>
     * 再兜一层 try/catch：{@code ChatContextRecorder} 自己已经吞掉写库异常，这条约定不能只依赖
     * "下游实现记得吞"——这里是响应式回调，抛出会把整条 {@code done} 事件打掉，
     * 客户端就收不到已经成功的回复了。
     */
    private void recordContext(Long userId, Long sessionId, ChatMessage target, ChatMessage saved, StreamState state) {
        try {
            chatContextRecorder.record(userId, sessionId, target.getId(), saved.getId(), saved.getModelCode(),
                    ChatContextRecorder.roundOf(saved.getSeqNo()),
                    state.contextShards == null ? List.of() : state.contextShards.get());
        } catch (RuntimeException e) {
            log.warn("分片元数据写入失败（不影响本轮回复）sessionId={} assistantMsgId={}",
                    sessionId, saved.getId(), e);
        }
    }

    /**
     * 固定开销（系统提示词 + 工具定义）的估算 token（② 期）。
     * <p>
     * 为什么必须扣掉它：装配器只知道"历史 + 摘要"要花多少，而真实 prompt 里还有一大块固定内容
     * ——实测一轮几乎空的对话（系统提示词 1651 字 + 6 个工具定义）就已经 5012 prompt tokens。
     * 不扣掉就会系统性超预算，预算形同虚设。
     * <p>
     * 提示词文本由调用方传入（就是真正注入的那一份），本方法不再自己读一次：
     * 两处各读一次会在提示词刷新的瞬间取到不同版本，估算与实物对不上。
     * <p>
     * 只估算一次并缓存：这些内容在一次请求内不会变，而估算要遍历 JSON schema（不便宜）。
     * 缓存按"提示词文本 + 工具定义文本"的指纹失效——后台改完提示词会立即重算。
     */
    private int estimateFixedOverhead(String system) {
        StringBuilder tools = new StringBuilder();
        for (org.springframework.ai.tool.ToolCallback callback : toolRegistry.callbacks()) {
            tools.append(callback.getToolDefinition().name())
                    .append(callback.getToolDefinition().description())
                    .append(callback.getToolDefinition().inputSchema());
        }
        int estimate = tokenEstimator.estimateMessage(system) + tokenEstimator.estimate(tools.toString());
        // 加上每轮消息骨架（role/分隔符）与工具调用协议开销的粗略常量
        estimate += FIXED_OVERHEAD_MESSAGE_SKELETON;
        cacheFixedOverhead(system.hashCode(), estimate);
        return estimate;
    }

    private void cacheFixedOverhead(int promptFingerprint, int estimate) {
        if (this.fixedOverheadFingerprint == promptFingerprint) {
            return;
        }
        this.fixedOverheadFingerprint = promptFingerprint;
        this.fixedOverheadCache = estimate;
        log.debug("固定开销估算缓存更新：promptFingerprint={} tokens={}", promptFingerprint, estimate);
    }

    /**
     * 用厂商返回的真实用量校准估算器（② 期）。
     * <p>
     * 这是整套 token 预算唯一能"自我纠正"的地方：估算器只是启发式，真实值每轮都有
     * （{@code chat_message.prompt_tokens}），把两者的比例反馈回去，几轮之后估算就贴近实际。
     */
    private void calibrateEstimate(StreamState state) {
        Integer promptTokens = state.usage.promptTokens();
        if (promptTokens == null || promptTokens <= 0 || state.estimatedPromptTokens <= 0) {
            return;
        }
        tokenEstimator.calibrate(promptTokens, state.estimatedPromptTokens);
        // 用 INFO 打：估算器是否在收敛，是"预算有没有真正起作用"的唯一可观测证据（DEBUG 线上看不到）
        log.info("记忆估算校准：真实prompt_tokens={} 估算={} 当前系数={}",
                promptTokens, state.estimatedPromptTokens, String.format("%.2f", tokenEstimator.factor()));
    }

    /**
     * 把阶段 1 的图片描述回填到图片消息上，供后续轮次的会话记忆回放。
     * <p>
     * <b>时序很关键：必须在这一轮结束后写，不能提前。</b>
     * 若在阶段 2 之前就写进库，记忆装配会在这条图片消息上回放摘要，
     * 而阶段 2 的当前用户消息里又带着同一份描述，模型会连着看到两遍——
     * 白花 token，还可能让回答变得啰嗦。
     * <p>
     * 写在这里还有个好处：它和助手消息落库处在同一个 {@code Mono} 回调里，
     * 客户端取消/超时时该回调根本不执行，于是<b>取消的轮次也不会写摘要</b>，
     * 与既有的「取消轮次不落库」天然一致，不需要额外兜底。
     * <p>
     * 回填失败只记日志：摘要写不进去，不该让一次已经成功的回复变成错误。
     * 真正保证「只写一次」的是 SQL 里的 {@code AND media_caption IS NULL}。
     */
    private void writeBackCaption(ChatMessage target, TurnInput input) {
        if (input.caption() == null) {
            return;
        }
        try {
            int updated = chatMessageMapper.updateMediaCaption(target.getId(), truncateCaption(input.caption()));
            if (updated == 0) {
                log.debug("图片摘要未回填（已存在或消息已删除）msgId={}", target.getId());
            }
        } catch (RuntimeException e) {
            log.warn("图片摘要回填失败 msgId={}，本轮回复不受影响", target.getId(), e);
        }
    }

    private static String truncateCaption(String caption) {
        return caption.length() <= MAX_CAPTION_CHARS ? caption : caption.substring(0, MAX_CAPTION_CHARS);
    }

    // ---------- 工具方法 ----------

    /** 定位本轮要回复的用户消息；未传 replyToMsgId 时取最近一条用户消息。 */
    private ChatMessage resolveTargetMessage(Long sessionId, Long replyToMsgId) {
        ChatMessage target = replyToMsgId == null
                ? chatMessageMapper.selectLatestUserMessage(sessionId)
                : chatMessageMapper.selectById(replyToMsgId);
        boolean valid = target != null
                && sessionId.equals(target.getSessionId())
                && target.getMsgRole() != null
                && target.getMsgRole() == CodeEnum.ChatMsgRole.USER.getCode();
        if (!valid) {
            throw new BizException(ErrorCode.BIZ_REJECTED, "replyToMsgId 无效：该会话下没有对应的用户消息");
        }
        return target;
    }

    /**
     * 本轮送入文本模型的输入。
     *
     * @param promptText 交给文本模型的用户消息
     * @param caption    图片轮次下阶段 1 产出的描述；文本轮次为 null（回填时据此判断要不要写库）
     */
    private record TurnInput(String promptText, String caption) {
    }

    /**
     * 解析本轮输入：图片轮次走两阶段，其余走原有的纯文本路径。
     */
    private TurnInput resolveTurnInput(Long userId, ChatMessage target) {
        Integer msgType = target.getMsgType();
        if (msgType != null && msgType == CodeEnum.ChatMsgType.IMAGE.getCode()) {
            return imageTurn(userId, target);
        }
        return new TurnInput(requireUserText(target), null);
    }

    /**
     * 图片轮次：阶段 1（视觉模型识别）→ 组装阶段 2 的用户消息。
     */
    private TurnInput imageTurn(Long userId, ChatMessage target) {
        Long mediaId = target.getMediaId();
        if (mediaId == null) {
            // 与「不是你的」区分开：这是数据完整性问题（正常流程下 2.24 已挡住），
            // 报它出来是为了排障时一眼看出是脏数据而不是权限问题。
            throw new BizException(ErrorCode.BIZ_REJECTED, "图片消息缺少 mediaId，无法生成回复");
        }
        // 归属校验。2.24 已经校验过，这里是真正读取图片字节的入口，再校验一次：
        // 越权的代价是「把别人的图片读出来描述给当前用户」，值得多花一条按主键 + userId + bizType 的查询。
        MediaFile media = ownedMediaResolver.require(mediaId, userId, MediaBizType.CHAT_IMAGE);
        String caption = visionAnalyzer.describe(media, target.getContentText());
        return new TurnInput(stageTwoText(caption), caption);
    }

    /**
     * 阶段 2 的用户消息：把图片描述交给文本模型组织回答。
     * <p>
     * 两点是刻意的：
     * <ul>
     *   <li>明确说明「这是摘要、不是原图，看不到的部分不要臆测」——否则模型容易顺着摘要
     *       把没识别出来的细节编出来；</li>
     *   <li>用户随图片一起发的文字<b>不在这里重复</b>：它在会话历史里会被回放，
     *       重复送一遍等于白花 token。纯图片消息（无文字）的历史里没有这一轮，
     *       所以本段提示语必须自带「请回应」的指令，而不能只丢一段描述过去。</li>
     * </ul>
     * 这里用字符串拼接而不是模板变量：用户消息的文本不参与模板渲染
     * （由 UserTextTemplateRenderingTest 锁定），所以描述里出现花括号也不会抛异常。
     */
    private static String stageTwoText(String caption) {
        return "用户发来了一张图片。下面是你看到的内容摘要（不是原图，摘要里没有的信息不要臆测）：\n"
                + caption
                + "\n请基于以上摘要回应用户。";
    }

    /**
     * 非图片轮次必须有文本才能交给文本模型。
     * 语音（msgType=3）暂时没有可送模型的文本，等 ASR 接入；这里明确拒绝，而不是把空串送给模型。
     */
    private static String requireUserText(ChatMessage target) {
        String text = target.getContentText();
        if (text == null || text.isBlank()) {
            throw new BizException(ErrorCode.BIZ_REJECTED,
                    "本轮消息没有文本内容，暂不支持生成回复（语音消息待 ASR 接入后开放）");
        }
        return text;
    }

    /** 供应商结束原因 → DDL 约定的 1/2/3/4；识别不了返回 null（列允许 NULL）。 */
    private static Integer mapFinishReason(String providerFinishReason) {
        if (providerFinishReason == null) {
            return null;
        }
        return switch (providerFinishReason.toLowerCase(Locale.ROOT)) {
            case "stop" -> CodeEnum.ChatFinishReason.NORMAL.getCode();
            case "length" -> CodeEnum.ChatFinishReason.LENGTH.getCode();
            case "content_filter" -> CodeEnum.ChatFinishReason.CONTENT_FILTER.getCode();
            default -> null;
        };
    }

    private static String truncate(String text) {
        if (text == null || text.length() <= MAX_REPLY_CHARS) {
            return text;
        }
        return text.substring(0, MAX_REPLY_CHARS);
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    /**
     * 单轮流式状态。Reactor 保证 doOnNext 与后续算子串行，故无需加锁。
     */
    private static final class StreamState {
        private final StringBuilder text = new StringBuilder();
        private String modelCode;
        /**
         * 本轮用量（prompt / completion / 缓存命中）。
         * <p>
         * 每来一个带 usage 的 chunk 就整体覆盖：DeepSeek 只在最后一块给用量，
         * 覆盖即是最终值；<b>不能累加</b>——同一轮的多个 chunk 带的是同一份累计值，
         * 累加会把 prompt_tokens 算成数倍（老代码里 {@code aggregate} 用的就是覆盖语义，
         * 这里是把它落成显式的值对象，避免"两个 Integer 各自赋值"再被误改为累加）。
         */
        private ModelCallUsage usage = ModelCallUsage.empty();
        private String providerFinishReason;
        /** 本轮是否已落库：防止「落库失败 → 错误分支再落一次」造成重复行。 */
        private boolean persisted;
        /** ② 期：记忆装配器对本轮 prompt 的估算（用于与真实 prompt_tokens 比对校准）。 */
        private int estimatedPromptTokens;
        /**
         * ③ 期：本轮分片元数据的回传槽（与 advisor 参数里是<b>同一个对象引用</b>）。
         * <p>
         * 存在 StreamState 而不是当参数往下传，是因为 {@link #persist} 由正常结束与错误分支
         * 两条路共用，放进状态里这两条路就都不需要额外参数。
         */
        private AtomicReference<List<ChatContextShard>> contextShards;
    }
}
