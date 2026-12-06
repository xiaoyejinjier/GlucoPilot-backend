package com.threadfit.glucopilot.ai.config;

import com.threadfit.glucopilot.ai.config.properties.AIProperties;
import com.threadfit.glucopilot.ai.advisor.MedicalGuardAdvisor;
import com.threadfit.glucopilot.ai.advisor.ChatMemoryReadAdvisor;
import com.threadfit.glucopilot.ai.advisor.KbPrefetchAdvisor;
import com.threadfit.glucopilot.ai.prompt.service.AiPromptTemplateService;
import com.threadfit.glucopilot.ai.tool.runtime.AiToolRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * AI ChatClient 装配：把提示词、Advisor 链、工具白名单一次性挂好。
 * <p>
 * <b>Advisor 链（顺序即执行顺序）</b>：
 * <ol>
 *   <li>{@link MedicalGuardAdvisor}（可选，{@code ai.guard.enabled}）——医疗安全硬拦截：
 *       命中敏感词的请求<b>根本不会发给模型</b>，直接返回固定话术。提示词里的合规约束是软约束，
 *       这一层是硬约束，保证底线不依赖模型发挥。
 *       <b>刻意不用框架的 {@code SafeGuardAdvisor}</b>：它扫的是 {@code prompt.getContents()}
 *       （含 SystemMessage），而我们的安全提示词本身就写着「开药」「剂量」，会导致**全体请求被误拦**。
 *       事故经过与正确语义见 {@link MedicalGuardAdvisor} 类注释。</li>
 *   <li>{@link ChatMemoryReadAdvisor}——注入会话历史（只读，写入仍由 Service 显式落库）。</li>
 * </ol>
 * <p>
 * <b>系统提示词不在这一层，也不再用 {@code defaultSystem} 烤死</b>：提示词进后台
 * （{@code ai_prompt_template}）之后，{@code defaultSystem} 只在构造 client 时取一次，
 * 后台改完必须重启才生效，等于白做。所以由调用方在请求级注入——对话只有一个调用点
 * （{@code ChatCompletionServiceImpl}），它每轮读一次 {@code systemPrompt(SceneCode.CHAT)}
 * 再 {@code .system(...)}；其余一次性场景（视觉、摘要、记忆抽取、内容审核、中英翻译）
 * 同样是调用点 {@code .system(...)}。<b>为什么不再用 advisor 注入</b>：那需要「丢弃已有
 * SystemMessage 再放一条」的替换语义，是个不报错的隐式契约；同样的效果放在调用点上
 * 一眼可见，且少一个必须与装配器协同的顺序常量。
 * <p>
 * <b>刻意不做的事</b>：没有挂 {@code SimpleLoggerAdvisor}。项目里已明确规定不把对话正文写进日志
 * （见 {@code application-dev.yaml} 对 Mapper 日志的处理）。需要临时排障时，可临时注册
 * {@code new SimpleLoggerAdvisor()}，或打开框架开关
 * {@code spring.ai.chat.client.observations.log-prompt: true}，用完务必关掉。
 */
@Slf4j
@Configuration
// 无 Key 部署可以设 spring.ai.model.chat=none 关掉文本 AI（此时不创建 ChatClient，调用会得到明确提示）。
@ConditionalOnExpression("'${spring.ai.model.chat:}' != 'none'")
@RequiredArgsConstructor
public class AiChatClientConfig {

    @Bean
    public ChatClient textChatClient(ChatClient.Builder autoConfiguredBuilder,
                                     AiPromptTemplateService promptTemplateService,
                                     ChatMemoryReadAdvisor chatMemoryReadAdvisor,
                                     KbPrefetchAdvisor kbPrefetchAdvisor,
                                     AiToolRegistry toolRegistry,
                                     AIProperties aiProperties) {
        List<Advisor> advisors = new ArrayList<>();
        Advisor medicalGuard = medicalGuard(aiProperties);
        if (medicalGuard != null) {
            advisors.add(medicalGuard);
        }
        advisors.add(chatMemoryReadAdvisor);
        // T5：命中医学词表就先替模型查一次知识库（不靠模型自觉），结果贴在本轮用户消息之前
        advisors.add(kbPrefetchAdvisor);
        // 顺序由 getOrder() 决定，与加入顺序无关：硬拦截 → 记忆装配；
        // 提示词不在这条链上——它由调用方在请求级 .system(...) 注入（见类注释）。

        // 自动装配的 Builder 是单例，clone() 后再改，避免污染框架/其它使用方的默认配置。
        //
        // ⚠️ 必须从注入的 Builder clone，不能改用静态工厂 ChatClient.builder(model) 手搓：
        // 工具是由 ToolCallingAdvisor 执行的，而该 Advisor 只存在于自动装配的 Builder 上
        // （由 ChatClientAutoConfiguration 注入）。手搓的 client 会静默丢掉全部工具与观测。
        //
        // 视觉 provider（{@link AiVisionClientConfig}）相反，是**有意手搓**的：
        // 它挂在另一个 ChatModel 上、根本无法从本 Builder clone，而且阶段 1「看图出描述」
        // 不需要也不应该有工具。两处结论相反，判据是「这个 client 要不要工具」，不是「能不能 clone」。
        return autoConfiguredBuilder.clone()
                // 刻意不写 defaultSystem：提示词由调用方每请求注入（见类注释）
                .defaultTemplateRenderer(promptTemplateService.renderer())
                .defaultAdvisors(advisors)
                // 用 defaultTools 而不是 defaultToolCallbacks：后者三个重载在 2.0.1 已全部过时。
                // 这条装配路径已由 AiToolCallingWiringTest 端到端验证（假 ChatModel 返回 tool_calls
                // 回合 → 断言工具真的执行、结果真的回喂），并顺带钉住「白名单名字 ↔ 真实工具名」一致。
                .defaultTools(toolRegistry.callbacks().toArray())
                .build();
    }

    /**
     * 后台任务通用 ChatClient（utility）：无工具、无 Advisor 的「裸」客户端。
     * <p>
     * <b>为什么不复用 {@code textChatClient}</b>：那个 client 上挂着记忆注入 Advisor、
     * CHAT 场景的提示词 Advisor 与全部工具。拿它做摘要/记忆抽取/翻译会同时发生三件坏事：
     * ① 把整段历史再塞一遍（摘要自己又变成了对话）；② 把"控糖助手"人设与医疗安全约束注入输入；
     * ③ 过程中模型可能去调工具查数据，而这类任务的语义是"只处理给定的这段文本"。
     * 所以这里和视觉链路一样**手搓**一个 client：同一个文本模型通道（"换模型"仍然只改一处），
     * 但不带工具、不带 Advisor；系统提示词与采样参数由各业务按自己的 {@code SceneCode} 取。
     * <p>
     * <b>叫 utility 而不是 summary</b>：它现在服务摘要、长期记忆抽取、社区内容审核、中英翻译四个场景。
     * 名字跟着「用途类别」而不是「第一个用户」走，避免第二个调用方进来时出现
     * {@code summaryClient} 却在做翻译这种读代码事故。
     */
    @Bean
    public ChatClient utilityChatClient(@Qualifier("glucopilotTextChatModel") ChatModel textChatModel,
                                        AiPromptTemplateService promptTemplateService) {
        return ChatClient.builder(textChatModel)
                .defaultTemplateRenderer(promptTemplateService.renderer())
                .build();
    }

    /** 未启用或未配置敏感词时不挂该 Advisor——空词表会给人一种「已经拦住了」的错觉。 */
    private static Advisor medicalGuard(AIProperties aiProperties) {
        AIProperties.GuardProperties guard = aiProperties.getGuard();
        if (!guard.isEnabled() || guard.getSensitiveWords() == null || guard.getSensitiveWords().isEmpty()) {
            log.warn("医疗安全硬拦截未启用（ai.guard.enabled/sensitive-words），当前仅依赖提示词的软约束");
            return null;
        }
        String failureResponse = StringUtils.hasText(guard.getFailureResponse())
                ? guard.getFailureResponse()
                : MedicalGuardAdvisor.DEFAULT_FAILURE_RESPONSE;
        log.info("医疗安全硬拦截已启用（只判用户消息，不判系统提示词），敏感词 {} 个",
                guard.getSensitiveWords().size());
        return new MedicalGuardAdvisor(guard.getSensitiveWords(), failureResponse);
    }
}
