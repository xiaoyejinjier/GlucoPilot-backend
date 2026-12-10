package com.threadfit.glucopilot.ai.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/**
 * CHAT 提示词 v6/v7 的「诚实性 + 改写纪律」契约。
 *
 * <p>起因是一次真机错例（2026-12-03）：用户问「睡眠呼吸暂停和血糖有关系吗」，那一轮模型既没调
 * search_knowledge 也没调任何知识库工具，却在回答里写「知识库没有收录睡眠呼吸暂停的官方条目」。
 * 没查却说没收录，比「库里确实没有」严重——它让用户以为系统查过了。
 *
 * <p>这个测试把两件事钉住：
 * <ol>
 *   <li>classpath 兜底提示词（没有 DB 提示词时用的那份）里必须有 search_knowledge 的说明与「没查不许说没收录」的规则；</li>
 *   <li>V140 迁移里播种的正文与 classpath 文件**逐字一致**——两份各写一份内容迟早会分叉，
 *       而分叉的后果是「DB 有这条规则、兜底没有」，换个环境行为就变了。</li>
 * </ol>
 */
class ChatPromptHonestyTest {

    private static final String PROMPT_RESOURCE = "prompts/chat/system.md";
    private static final String MIGRATION_RESOURCE =
            "db/migration/V140__chat_prompt_v7_consult_summary.sql";

    @Test
    @DisplayName("兜底提示词应写明知识库工具与「没查不许说没收录」")
    void fallbackPromptKeepsKnowledgeHonesty() throws IOException {
        String prompt = read(PROMPT_RESOURCE);

        assertThat(prompt)
                .as("v4 里根本没提过 search_knowledge，模型只能从函数列表里猜它存在")
                .contains("search_knowledge");
        assertThat(prompt).contains("没查就不能下结论");
        assertThat(prompt).contains("查过才有着落");
        assertThat(prompt)
                .as("三种结果（有命中 / 零命中 / 未启用）的措辞必须分开写，否则模型会把「没查」说成「没收录」")
                .contains("hitCount>0")
                .contains("hitCount=0")
                .contains("enabled=false");
        assertThat(prompt)
                .as("v6 补的改写纪律：历史只补指代，不许把上一轮主题替换进本轮检索词")
                .contains("检索词只覆盖本轮");
    }

    @Test
    @DisplayName("V140 迁移的正文应与 classpath 兜底提示词逐字一致")
    void migrationBodyMatchesClasspathPrompt() throws IOException {
        String prompt = read(PROMPT_RESOURCE);
        String sql = read(MIGRATION_RESOURCE).replace("''", "'");

        assertThat(sql)
                .as("迁移里必须包含完整正文，否则灌库的那份与兜底那份就不是同一个提示词")
                .contains(prompt);
    }

    @Test
    @DisplayName("提示词正文不能出现花括号与方括号（ST 模板会当成变量表达式）")
    void promptIsTemplateSafe() throws IOException {
        String prompt = read(PROMPT_RESOURCE);

        assertThat(prompt).doesNotContain("{").doesNotContain("}").doesNotContain("[").doesNotContain("]");
    }

    @Test
    @DisplayName("V140 只启用 v7，其余版本停用")
    void migrationEnablesOnlyV7() throws IOException {
        String sql = read(MIGRATION_RESOURCE);

        assertThat(sql).contains("version_no = 7").contains("version_no <> 7");
    }

    private String read(String resource) throws IOException {
        try (InputStream in = new ClassPathResource(resource).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
