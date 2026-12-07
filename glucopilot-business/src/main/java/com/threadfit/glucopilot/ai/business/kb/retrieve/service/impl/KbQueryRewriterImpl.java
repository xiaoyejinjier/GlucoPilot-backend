package com.threadfit.glucopilot.ai.business.kb.retrieve.service.impl;

import com.threadfit.glucopilot.ai.business.chat.entity.ChatMessage;
import com.threadfit.glucopilot.ai.business.chat.mapper.ChatMessageMapper;
import com.threadfit.glucopilot.ai.business.kb.retrieve.service.KbQueryRewriter;
import com.threadfit.glucopilot.ai.client.AiChatClientRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 指代改写：把「那它有什么副作用」变成「二甲双胍有什么副作用」（T5）。
 *
 * <h2>为什么把判据写在这里，而不是交给模型</h2>
 * 模型无法判断"这句话该不该被改写"——它只会照着做。触发条件必须是代码里的硬判据：
 * 本轮短 + 有指代 + 有上文，三条同时成立。少一条就白付一次调用，多一条就把长问句也交给它改写、
 * 反而可能把明明白白的问题改歪。
 *
 * <h2>为什么只取用户消息</h2>
 * 改写要的是「用户在说什么」。把助手的长回答塞进上下文，既费 token 又会把检索词带偏到
 * 助手自己的措辞上（那是我们已经生成过的内容，对召回没有新信息）。
 */
@Slf4j
@Service
    /**
     * <p>指代改写：只在"短问句 + 含指代词 + 有上一轮"三条同时成立时，把「它」「这个」换成上一轮的主题。</p>
     * <p>三条门槛都是为了省钱与降噪：长问句通常自带上下文；没有上一轮就没有可替换的对象；
     * 改写失败必须原样返回（宁可查得差一点，也不能把用户的问题改错）。</p>
     */
public class KbQueryRewriterImpl implements KbQueryRewriter {

    /** 超过这个长度就不是「追问」，不需要消解指代。 */
    private static final int SHORT_QUERY_CHARS = 12;

    /** 只回看最近几条用户消息：再多也不会有更早的指代对象。 */
    private static final int RECENT_MESSAGES = 6;

    /** 送进 prompt 的上下文最多带几条用户消息。 */
    private static final int CONTEXT_TURNS = 3;

    /** 改写结果的上限：检索词不该是一条长句。 */
    private static final int MAX_REWRITTEN_CHARS = 60;

    /** 指代词表：出现任意一个才值得改写。 */
    private static final String[] ANAPHORA = {
            "它", "这个", "那个", "那种", "这种", "这些", "那些", "上面", "刚才", "之前", "还有呢"
    };

    private static final String SYSTEM_PROMPT = """
            你是检索词改写器。把用户最后这句追问改写成一句不依赖上下文、可以直接用于资料检索的问题。
            规则：
            1 只输出改写后的一句话，不要解释，不要引号，不要换行；
            2 补全指代对象（它/这个/那种分别指什么），保持用户原本的意图；
            3 不超过 40 个字；
            4 如果这句追问本身已经能独立检索，原样返回。
            """;

    private final ChatMessageMapper chatMessageMapper;

    private final AiChatClientRegistry chatClientRegistry;

    /**
     * 构造改写器。
     * @param chatMessageMapper 用来取最近几条用户消息（只回看用户说的，不看模型回答）
     * @param registry 提供底模客户端（改写用便宜的那个）
     * @param properties 知识库配置（是否启用、回看条数、超时）
     * @param chatMessageMapper 对话消息 Mapper（只读最近若干条用户消息，用于指代改写）
     * @param chatClientRegistry 对话客户端注册表（只取无工具的 utility client）
     */
    public KbQueryRewriterImpl(ChatMessageMapper chatMessageMapper, AiChatClientRegistry chatClientRegistry) {
        this.chatMessageMapper = chatMessageMapper;
        this.chatClientRegistry = chatClientRegistry;
    }

    @Override
    /**
     * {@inheritDoc}
     * @param query 检索问句或 SQL 条件（按方法说明）
     * @param sessionId 会话 ID（`chat_session.id`）
     */
    public String rewrite(String query, Long sessionId) {
        String raw = query == null ? "" : query.trim();
        if (raw.isEmpty() || sessionId == null || raw.length() > SHORT_QUERY_CHARS || !hasAnaphora(raw)) {
            return raw;
        }
        List<String> turns = recentUserTurns(sessionId);
        if (turns.isEmpty()) {
            return raw;
        }
        if (!chatClientRegistry.utilityAvailable()) {
            // 没配模型（或部署时关了 AI）就安静跳过：改写是增强，不是能力
            return raw;
        }
        try {
            String rewritten = chatClientRegistry.utilityClient().prompt()
                    .messages(new SystemMessage(SYSTEM_PROMPT), new UserMessage(buildInput(turns, raw)))
                    .call()
                    .content();
            String cleaned = clean(rewritten);
            if (cleaned.isEmpty()) {
                return raw;
            }
            log.info("知识库查询已改写：{} -> {}", raw, cleaned);
            return cleaned;
        } catch (RuntimeException e) {
            // 改写只是润色：失败就用原句，绝不因为它让一次检索整体失败
            log.warn("知识库查询改写失败，回退原句：{}", e.toString());
            return raw;
        }
    }

    private List<String> recentUserTurns(Long sessionId) {
        List<ChatMessage> recent;
        try {
            recent = chatMessageMapper.selectRecentBySession(sessionId, RECENT_MESSAGES);
        } catch (RuntimeException e) {
            // 读历史失败也必须能检索（换个库/换张表的场景很常见）
            log.warn("读取最近消息失败，跳过查询改写：{}", e.toString());
            return List.of();
        }
        List<String> turns = new ArrayList<>();
        if (recent == null) {
            return turns;
        }
        for (ChatMessage message : recent) {
            if (message.getMsgRole() != null && message.getMsgRole() == 1
                    && message.getContentText() != null && !message.getContentText().isBlank()) {
                turns.add(message.getContentText().trim());
            }
        }
        // 越靠后的越新；swap 到正序，便于 prompt 里按「越晚越靠下」排列
        java.util.Collections.reverse(turns);
        if (turns.size() > CONTEXT_TURNS) {
            turns = new ArrayList<>(turns.subList(turns.size() - CONTEXT_TURNS, turns.size()));
        }
        return turns;
    }

    private static boolean hasAnaphora(String text) {
        for (String token : ANAPHORA) {
            if (text.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static String buildInput(List<String> turns, String raw) {
        StringBuilder builder = new StringBuilder();
        builder.append("最近几轮用户消息（越往后越新）：\n");
        for (int i = 0; i < turns.size(); i++) {
            builder.append(i + 1).append(". ").append(turns.get(i)).append('\n');
        }
        builder.append("\n这句追问：").append(raw);
        return builder.toString();
    }

    private static String clean(String output) {
        if (output == null) {
            return "";
        }
        String text = output.trim();
        // 模型偶尔会把整句用引号包住，或者多输出一行解释
        int newline = text.indexOf('\n');
        if (newline > 0) {
            text = text.substring(0, newline).trim();
        }
        if (text.length() >= 2 && (text.startsWith("\"") || text.startsWith("「") || text.startsWith("“"))) {
            text = text.substring(1);
        }
        if (text.length() >= 1 && (text.endsWith("\"") || text.endsWith("」") || text.endsWith("”"))) {
            text = text.substring(0, text.length() - 1);
        }
        text = text.trim();
        if (text.length() > MAX_REWRITTEN_CHARS) {
            text = text.substring(0, MAX_REWRITTEN_CHARS);
        }
        return text;
    }
}
