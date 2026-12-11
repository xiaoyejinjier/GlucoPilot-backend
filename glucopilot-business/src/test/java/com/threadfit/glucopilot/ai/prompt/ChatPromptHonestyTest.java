package com.threadfit.glucopilot.ai.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/**
 * CHAT 提示词（v6 起）的「诚实性 + 改写纪律 + 出处纪律」契约。
 *
 * <p>起因有两次真机错例：
 * <ol>
 *   <li>2026-12-03 用户问「睡眠呼吸暂停和血糖有关系吗」，那轮模型既没调 search_knowledge 也没调任何知识库工具，
 *       却写「知识库没有收录睡眠呼吸暂停的官方条目」——没查却说没收录，让用户以为系统查过了；</li>
 *   <li>2026-12-11 黑盒测试问「二甲双胍常见副作用」，同样没有检索（kb_query_log 0 行），却写
 *       「根据《二甲双胍用药说明》…」——凭记忆写出处比不引用更危险，用户会以为这段经过审核。</li>
 * </ol>
 *
 * <p>这个测试钉三件事：
 * <ol>
 *   <li>classpath 兜底提示词（没有 DB 提示词时用的那份）里必须有知识库工具说明、三种结果措辞、改写纪律、出处纪律；</li>
 *   <li>**版本号最大的那份 CHAT 提示词迁移**里播种的正文与 classpath 文件逐字一致——两份各写一份迟早分叉；</li>
 *   <li>那份迁移只启用它自己的版本号，其余版本停用。</li>
 * </ol>
 *
 * <p>迁移文件是**动态查找**的，不是写死常量：写死过一次（V138 改成 V140 时全红），每加一版提示词都要回来改常量，
 * 这种耦合迟早还会断。
 */
class ChatPromptHonestyTest {

    private static final String PROMPT_RESOURCE = "prompts/chat/system.md";
    private static final Pattern MIGRATION_NAME = Pattern.compile("V(\\d+)__.*chat_prompt.*\\.sql");
    /** 文件名里的提示词版本号（{@code chat_prompt_v8_...} 里的 8），与 Flyway 版本号不是一回事。 */
    private static final Pattern PROMPT_VERSION = Pattern.compile("chat_prompt_v(\\d+)", Pattern.CASE_INSENSITIVE);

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
    @DisplayName("兜底提示词应禁止「凭记忆写出处」")
    void fallbackPromptForbidsFabricatedCitation() throws IOException {
        String prompt = read(PROMPT_RESOURCE);

        assertThat(prompt)
                .as("v8 新增规则 13：引用格式只能来自本轮 search_knowledge 结果")
                .contains("出处必须来自本轮工具结果")
                .contains("书名号");
    }

    @Test
    @DisplayName("最新 CHAT 提示词迁移的正文应与 classpath 兜底提示词逐字一致")
    void migrationBodyMatchesClasspathPrompt() throws IOException {
        String prompt = read(PROMPT_RESOURCE);
        Migration latest = latestChatMigration();

        assertThat(latest.sql().replace("''", "'"))
                .as("迁移 %s 里必须包含完整正文，否则灌库的那份与兜底那份就不是同一个提示词", latest.file())
                .contains(prompt);
    }

    @Test
    @DisplayName("提示词正文不能出现花括号与方括号（ST 模板会当成变量表达式）")
    void promptIsTemplateSafe() throws IOException {
        String prompt = read(PROMPT_RESOURCE);

        assertThat(prompt).doesNotContain("{").doesNotContain("}").doesNotContain("[").doesNotContain("]");
    }

    @Test
    @DisplayName("最新 CHAT 提示词迁移只启用它自己的版本，其余停用")
    void migrationEnablesOnlyItsOwnVersion() throws IOException {
        Migration latest = latestChatMigration();

        assertThat(latest.sql())
                .as("迁移 %s 里的 version_no 是提示词版本（v8），不是 Flyway 的 V142", latest.file())
                .contains("version_no = " + latest.promptVersion())
                .contains("version_no <> " + latest.promptVersion());
    }

    /** 一份 CHAT 提示词迁移：文件名、提示词版本号（v7/v8…）、正文。 */
    private record Migration(String file, int promptVersion, String sql) {}

    /**
     * 找出版本号最大的 CHAT 提示词迁移。
     *
     * <p>先在源码目录找，找不到再退回 {@code target/classes}（IDE 里直接跑单测时可能没有源码目录）。
     */
    private Migration latestChatMigration() throws IOException {
        Path dir = Path.of("src", "main", "resources", "db", "migration");
        if (!Files.isDirectory(dir)) {
            dir = Path.of("target", "classes", "db", "migration");
        }
        assertThat(dir).as("找不到迁移目录：%s", dir).isDirectory();

        List<Path> candidates;
        try (Stream<Path> files = Files.list(dir)) {
            candidates =
                    files.filter(p -> MIGRATION_NAME.matcher(p.getFileName().toString()).matches())
                            .sorted(Comparator.comparingInt(p -> versionOf(p.getFileName().toString())))
                            .toList();
        }
        assertThat(candidates).as("db/migration 下应该有 CHAT 提示词迁移").isNotEmpty();

        Path latest = candidates.get(candidates.size() - 1);
        String name = latest.getFileName().toString();
        return new Migration(name, promptVersionOf(name), Files.readString(latest, StandardCharsets.UTF_8));
    }

    private int promptVersionOf(String fileName) {
        Matcher m = PROMPT_VERSION.matcher(fileName);
        assertThat(m.find()).as("文件名里应该有 chat_prompt_vN：%s", fileName).isTrue();
        return Integer.parseInt(m.group(1));
    }

    private int versionOf(String fileName) {
        Matcher m = MIGRATION_NAME.matcher(fileName);
        assertThat(m.matches()).as("不是 CHAT 提示词迁移：%s", fileName).isTrue();
        return Integer.parseInt(m.group(1));
    }

    private String read(String resource) throws IOException {
        try (InputStream in = new ClassPathResource(resource).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
