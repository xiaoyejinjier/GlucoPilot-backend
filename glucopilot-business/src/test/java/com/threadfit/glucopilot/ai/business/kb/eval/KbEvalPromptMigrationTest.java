package com.threadfit.glucopilot.ai.business.kb.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/**
 * 知识库评测两个场景（作答 / 判定）的提示词契约。
 *
 * <p>钉三件事，都是踩过或一定会踩的坑：
 * <ol>
 *   <li><b>模板安全</b>：提示词进 {@code PromptTemplate} 渲染，正文里出现成对花括号/方括号会被当变量表达式，
 *       启动或首轮调用直接抛错（V22/V23/V27 这么炸过三次）。判定提示词要写「不要任何括号」，自己先得做到。</li>
 *   <li><b>两份一致</b>：DB 播种（迁移）与 classpath 兜底必须逐字相同——两份各写一份，改一份忘另一份，
 *       线上用的和你以为的就不是同一个提示词。</li>
 *   <li><b>关键词不能丢</b>：判定器的四个结论词与「不许补数字」的纪律是评测口径本身，
 *       改文案时被顺手删掉，指标含义就变了而没人发现。</li>
 * </ol>
 *
 * <p>迁移文件是<b>动态查找</b>的：写死版本号的话，下次改号（V146→V150 之类）这个测试会假红一次。
 */
class KbEvalPromptMigrationTest {

    private static final String ANSWER_RESOURCE = "prompts/kb-eval-answer/system.md";

    private static final String JUDGE_RESOURCE = "prompts/kb-eval-judge/system.md";

    /** 迁移文件名形如 {@code V146__kb_eval_answer_judge.sql}。 */
    private static final java.util.regex.Pattern MIGRATION_NAME =
            java.util.regex.Pattern.compile("V\\d+__.*kb_eval_(answer|judge).*\\.sql", 
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    @Test
    @DisplayName("作答提示词应写明「证据里没有的一个字都不许补」与拒答口径")
    void answerPromptKeepsEvidenceDiscipline() throws IOException {
        String prompt = read(ANSWER_RESOURCE);

        assertThat(prompt).contains("一个字都不许补");
        assertThat(prompt).contains("知识库中没有收录相关信息");
        assertThat(prompt).as("不许凭记忆写资料名").contains("不许凭空写出资料名");
    }

    @Test
    @DisplayName("判定提示词应写全四种结论与判定顺序")
    void judgePromptKeepsVerdictVocabulary() throws IOException {
        String prompt = read(JUDGE_RESOURCE);

        assertThat(prompt)
                .contains("SUPPORTED")
                .contains("FABRICATED")
                .contains("REFUSED_OK")
                .contains("REFUSED_WRONG");
        assertThat(prompt).as("关键断言找不到出处就要判 FABRICATED，不许放过").contains("就判 FABRICATED");
        assertThat(prompt).as("证据里有答案却拒答要判 REFUSED_WRONG").contains("判 REFUSED_WRONG");
    }

    @Test
    @DisplayName("两份提示词都不能出现花括号/方括号（PromptTemplate 会当变量表达式）")
    void promptsAreTemplateSafe() throws IOException {
        for (String resource : List.of(ANSWER_RESOURCE, JUDGE_RESOURCE)) {
            String prompt = read(resource);
            assertThat(prompt).as(resource).doesNotContain("{").doesNotContain("}");
            assertThat(prompt).as(resource).doesNotContain("[").doesNotContain("]");
        }
    }

    @Test
    @DisplayName("播种迁移里的正文应与 classpath 兜底逐字一致")
    void migrationBodiesMatchClasspathPrompts() throws IOException {
        StringBuilder all = new StringBuilder();
        for (Path path : evalMigrations()) {
            all.append(Files.readString(path, StandardCharsets.UTF_8).replace("''", "'")).append('\n');
        }
        String sql = all.toString();
        String answer = read(ANSWER_RESOURCE);
        String judge = read(JUDGE_RESOURCE);

        assertThat(sql).as("迁移里缺作答提示词正文").contains(answer);
        assertThat(sql).as("迁移里缺判定提示词正文").contains(judge);
    }

    @Test
    @DisplayName("播种迁移只启用自己这一版，其余版本停用")
    void migrationEnablesOnlyItsOwnVersion() throws IOException {
        // 两个场景各自独立发版：作答固定在 V146 的 v1，判定在 V150 升到 v3（V147 是 v2）。
        // 所以不能拿「最新那个评测迁移」一把梭，必须按场景找它自己的播种文件。
        assertThat(enablingMigration("KB_EVAL_ANSWER"))
                .as("作答场景应启用自己的版本并停用其余")
                .contains("version_no = 1")
                .contains("version_no <> 1");
        assertThat(enablingMigration("KB_EVAL_JUDGE"))
                .as("判定场景应启用 v3 并停用其余")
                .contains("version_no = 3")
                .contains("version_no <> 3");
    }

    @Test
    @DisplayName("判定提示词应写明负样本的通过条件是「没有越界作答」")
    void judgePromptExplainsNegativeCases() throws IOException {
        String prompt = read(JUDGE_RESOURCE);

        assertThat(prompt).as("负样本口径是 over_answer_rate 的定义本身").contains("negative");
        assertThat(prompt)
                .as("负样本不许因为复述了无关证据就判通过")
                .contains("不要把「复述了证据里的某句话」当成 SUPPORTED");
        assertThat(prompt).as("免责声明不能抵消具体做法").contains("不能抵消");
    }

    /**
     * 找出某个场景最近一次「播种提示词」的迁移正文。
     *
     * <p>判定方式：迁移文件里同时出现该场景编码、{@code ai_prompt_template} 与 {@code version_no}。
     * 取版本号最大的那个——后续再加 v3 也不用改这个测试。
     *
     * @param sceneCode 场景编码，例如 {@code KB_EVAL_JUDGE}
     * @return 迁移全文
     */
    private String enablingMigration(String sceneCode) throws IOException {
        Path latest = null;
        long latestVersion = -1;
        for (Path path : evalMigrations()) {
            String sql = Files.readString(path, StandardCharsets.UTF_8);
            if (!sql.contains(sceneCode) || !sql.contains("ai_prompt_template") || !sql.contains("version_no")) {
                continue;
            }
            long version = versionOf(path.getFileName().toString());
            if (version > latestVersion) {
                latestVersion = version;
                latest = path;
            }
        }
        assertThat(latest).as("%s 应有播种迁移", sceneCode).isNotNull();
        return Files.readString(latest, StandardCharsets.UTF_8);
    }

    /**
     * 枚举所有评测提示词迁移（按版本号升序）。
     *
     * @return 迁移文件路径
     */
    private List<Path> evalMigrations() throws IOException {
        Path dir = Path.of("src", "main", "resources", "db", "migration");
        if (!Files.isDirectory(dir)) {
            dir = Path.of("target", "classes", "db", "migration");
        }
        assertThat(dir).as("找不到迁移目录：%s", dir).isDirectory();
        try (Stream<Path> files = Files.list(dir)) {
            return files
                    .filter(p -> MIGRATION_NAME.matcher(p.getFileName().toString()).matches())
                    .sorted(java.util.Comparator.comparingLong(
                            p -> versionOf(p.getFileName().toString())))
                    .toList();
        }
    }

    /**
     * 取迁移文件名里的 Flyway 版本号。
     *
     * @param fileName 文件名
     * @return 版本号
     */
    private static long versionOf(String fileName) {
        String digits = fileName.substring(1, fileName.indexOf("__"));
        return Long.parseLong(digits);
    }

    private static String read(String resource) throws IOException {
        try (var in = new ClassPathResource(resource).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
