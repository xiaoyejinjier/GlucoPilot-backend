package com.threadfit.glucopilot.localization.service;


import static com.threadfit.glucopilot.localization.dto.LocalizationDtos.*;

import static org.junit.jupiter.api.Assertions.*;

import com.threadfit.glucopilot.ai.business.translation.service.EnglishTranslator;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.common.mybatis.MyBatisTestMappers;
import com.threadfit.glucopilot.community.shared.support.CommunityTestMappers;
import com.threadfit.glucopilot.localization.mapper.LocalizationMapper;

import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import tools.jackson.databind.ObjectMapper;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

class LocalizationServiceTest {
    private JdbcTemplate jdbc;
    private LocalizationService service;
    private final com.threadfit.glucopilot.consultation.service.ConsultationService consultations =
            org.mockito.Mockito.mock(com.threadfit.glucopilot.consultation.service.ConsultationService.class);
    private java.sql.Connection migrationConnection;
    private final AtomicInteger calls = new AtomicInteger();

    @BeforeEach
    void setup() throws Exception {
        var ds =
                new DriverManagerDataSource(
                        "jdbc:h2:mem:locale_"
                                + UUID.randomUUID()
                                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                        "sa",
                        "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute(
                "CREATE TABLE user_account(id BIGINT PRIMARY KEY,account_status INT DEFAULT"
                        + " 1,is_deleted INT DEFAULT 0)");
        jdbc.execute(
                "CREATE TABLE user_profile(user_id BIGINT PRIMARY KEY,nickname"
                    + " VARCHAR(64),avatar_url VARCHAR(512),bio VARCHAR(160) DEFAULT '',is_deleted"
                    + " INT DEFAULT 0)");
        jdbc.execute(
                "CREATE TABLE cms_news(id BIGINT PRIMARY KEY,title VARCHAR(128),summary_text"
                        + " VARCHAR(512),content_body TEXT,publish_status INT DEFAULT 1,publish_at"
                        + " TIMESTAMP DEFAULT CURRENT_TIMESTAMP,is_deleted INT DEFAULT"
                        + " 0,community_managed INT DEFAULT 1,blogger_id BIGINT DEFAULT 1)");
        jdbc.execute(
                "CREATE TABLE community_blogger(id BIGINT PRIMARY KEY,user_id BIGINT,enabled INT"
                        + " DEFAULT 1)");
        jdbc.execute(
                "CREATE TABLE community_article(news_id BIGINT PRIMARY KEY,state"
                        + " VARCHAR(24),author_user_id BIGINT)");
        jdbc.execute(
                "CREATE TABLE community_article_access(news_id BIGINT PRIMARY KEY,visibility"
                        + " VARCHAR(16))");
        jdbc.execute("CREATE TABLE community_article_reader(news_id BIGINT,user_id BIGINT)");
        jdbc.execute("CREATE TABLE community_article_hidden(news_id BIGINT,user_id BIGINT)");
        jdbc.execute(
                "CREATE TABLE community_follow(follower_id BIGINT,target_key VARCHAR(32),following"
                        + " INT)");
        migrationConnection = ds.getConnection();
        var migration =
                new ResourceDatabasePopulator(
                        new ClassPathResource("db/migration/V39__english_content_cache.sql"));
        migration.setSqlScriptEncoding("UTF-8");
        migration.populate(migrationConnection);
        // V54 给缓存表补了提示词版本列；本用例只跑 V39 建表，这里按同一列定义补上。
        // H2 在 MODE=MySQL 下执行 ALTER TABLE ADD COLUMN 后会重建这张表，把 V39 的 CHECK 表达式
        // 弄成空串（之后任何插入都报 "Check constraint invalid: chk_cl_kind: "），所以先摘掉这两条约束。
        // 取值约束本身由 V39 的 DDL 在 MySQL 上保证，用例关心的是服务行为，不是 H2 的约束实现。
        jdbc.execute("ALTER TABLE content_localization DROP CONSTRAINT chk_cl_kind");
        jdbc.execute("ALTER TABLE content_localization DROP CONSTRAINT chk_cl_status");
        jdbc.execute("ALTER TABLE content_localization ADD COLUMN prompt_ver VARCHAR(32)");
        // H2的DROP CHECK拼写是DROP CONSTRAINT；其余V97约束扩展使用真实迁移内容。
        jdbc.execute("ALTER TABLE content_localization ADD CONSTRAINT chk_cl_kind CHECK"
                + " (kind IN ('ARTICLE_PREVIEW','ARTICLE_BODY','PROFILE_NAME'))");
        String consultationMigration = new ClassPathResource("db/migration/V97__consultation_english_content.sql")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8)
                .replace("DROP CHECK", "DROP CONSTRAINT");
        new ResourceDatabasePopulator(new org.springframework.core.io.ByteArrayResource(
                consultationMigration.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .populate(migrationConnection);
        jdbc.update("INSERT INTO user_account(id) VALUES(1),(2),(3)");
        jdbc.update(
                "INSERT INTO user_profile(user_id,nickname)"
                        + " VALUES(1,'小林'),(2,'用户_abc123'),(3,'Alice')");
        jdbc.update(
                "INSERT INTO cms_news(id,title,summary_text,content_body) VALUES(10,'文章甲','摘要甲','正文"
                        + " 5.2 mmol/L')");
        jdbc.update("INSERT INTO community_article VALUES(10,'PUBLISHED',1)");
        service =
                new LocalizationService(
                        MyBatisTestMappers.mapper(jdbc, LocalizationMapper.class),
                        CommunityTestMappers.community(jdbc),
                        consultations,
                        translator((kind, source) -> {
                            calls.incrementAndGet();
                            var out = new LinkedHashMap<String, String>();
                            source.forEach((key, value) -> out.put(key, "English " + value));
                            return out;
                        }),
                        new ObjectMapper());
    }

    @AfterEach
    void close() throws Exception {
        service.close();
        try {
            jdbc.execute("DROP ALL OBJECTS");
        } finally {
            migrationConnection.close();
        }
    }

    @Test
    void nullArticleBodyStillReturnsAnEmptyReadableSource() {
        jdbc.update("UPDATE cms_news SET content_body=NULL WHERE id=10");
        var result = get(2, "ARTICLE_BODY", "10");
        assertEquals("READY", result.status());
        assertEquals(Map.of("body", ""), result.source());
        assertEquals(Map.of("body", ""), result.translated());
        assertEquals(0, calls.get());
    }

    /** 翻译器接口现在是「文本进、文本出」+ 提示词版本；用例只关心前者，版本号固定。 */
    private static EnglishTranslator translator(
            java.util.function.BiFunction<String, Map<String, String>, Map<String, String>> body) {
        return new EnglishTranslator() {
            @Override
            public Map<String, String> translate(String kind, Map<String, String> source) {
                return body.apply(kind, source);
            }

            @Override
            public String promptVersion() {
                return "translation@v1";
            }
        };
    }

    private Request request(String kind, String id, boolean retry) {
        return new Request(List.of(new Item(kind, id)), retry);
    }

    private Result get(long user, String kind, String id) {
        return service.localize(user, request(kind, id, false)).getFirst();
    }

    private Result ready(long user, String kind, String id) throws Exception {
        for (int n = 0; n < 100; n++) {
            var result = get(user, kind, id);
            if (result.status().equals("READY")) return result;
            Thread.sleep(10);
        }
        throw new AssertionError("Translation not completed");
    }

    private com.threadfit.glucopilot.consultation.dto.ConsultationDtos.CaseView consultation(
            boolean visible, boolean paid) {
        var report = new com.threadfit.glucopilot.consultation.dto.ConsultationDtos.ReportView(
                210L, 21L, true, paid ? "UNLOCKED" : "LOCKED", 100, "医生", "内科",
                paid ? "评估内容 5.2 mmol/L" : null,
                paid ? "按原方案 10 mg" : null,
                paid ? "请于 7 天后复查" : null, null);
        return new com.threadfit.glucopilot.consultation.dto.ConsultationDtos.CaseView(
                21L, "问诊标题", "GLUCOSE", "REPORT_READY", "问诊标题", "匿名糖友", true, null,
                visible ? "症状描述" : null, visible ? "血糖 5.2 mmol/L" : null,
                visible ? "用药 10 mg" : null, visible, visible, false, false,
                visible ? report : null, "血糖波动", 0, false, false);
    }

    @Test
    void consultationPublicTitleDoesNotIncludePrivateDetailsOrLockedReport() throws Exception {
        org.mockito.Mockito.when(consultations.detail(3, 21)).thenReturn(consultation(false, false));
        var title = ready(3, "CONSULTATION_PREVIEW", "21");
        assertEquals(Map.of("title", "问诊标题"), title.source());
        for (String kind : List.of("CONSULTATION_DETAIL", "CONSULTATION_REPORT")) {
            var denied = get(3, kind, "21");
            assertEquals("UNAVAILABLE", denied.status());
            assertTrue(denied.source().isEmpty());
            assertTrue(denied.translated().isEmpty());
            assertEquals("", denied.sourceHash());
        }
        assertEquals(1, calls.get());
    }

    @Test
    void consultationDetailsAndPaidReportRecheckAccessBeforeReadingCachedTranslation() throws Exception {
        org.mockito.Mockito.when(consultations.detail(2, 21)).thenReturn(consultation(true, false));
        assertEquals("READY", ready(2, "CONSULTATION_DETAIL", "21").status());
        assertEquals("UNAVAILABLE", get(2, "CONSULTATION_REPORT", "21").status());
        org.mockito.Mockito.when(consultations.detail(2, 21)).thenReturn(consultation(true, true));
        var report = ready(2, "CONSULTATION_REPORT", "21");
        assertEquals("评估内容 5.2 mmol/L", report.source().get("assessment"));
        assertEquals("按原方案 10 mg", report.source().get("medicationAdvice"));
        assertEquals("请于 7 天后复查", report.source().get("followUpAdvice"));
        int count = calls.get();
        assertEquals("READY", get(2, "CONSULTATION_REPORT", "21").status());
        assertEquals(count, calls.get());
        org.mockito.Mockito.when(consultations.detail(3, 21)).thenReturn(consultation(false, false));
        assertEquals("UNAVAILABLE", get(3, "CONSULTATION_DETAIL", "21").status());
        assertEquals("UNAVAILABLE", get(3, "CONSULTATION_REPORT", "21").status());
        // 撤销医生资格或付费权限后，已有READY缓存也不能授予访问权。
        org.mockito.Mockito.when(consultations.detail(2, 21)).thenReturn(consultation(false, false));
        var denied = get(2, "CONSULTATION_REPORT", "21");
        assertEquals("UNAVAILABLE", denied.status());
        assertTrue(denied.source().isEmpty());
        assertTrue(denied.translated().isEmpty());
        assertEquals("", denied.sourceHash());
        assertEquals(count, calls.get());
    }

    @Test
    void generalTranslationAuditDoesNotExposeConsultationPrivateCache() throws Exception {
        org.mockito.Mockito.when(consultations.detail(2, 21)).thenReturn(consultation(true, true));
        ready(2, "CONSULTATION_REPORT", "21");
        ready(2, "ARTICLE_PREVIEW", "10");
        var mapper = MyBatisTestMappers.mapper(jdbc, LocalizationMapper.class);
        var page = mapper.selectAuditPage(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 20), null, null);
        assertEquals(1, page.getRecords().size());
        assertEquals("ARTICLE_PREVIEW", page.getRecords().getFirst().getKind());
        assertTrue(mapper.selectAuditPage(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 20),
                "CONSULTATION_REPORT", null).getRecords().isEmpty());
    }

    @Test
    void articleBodyDoesNotWaitForBusyPreviewAndNameWorkers() throws Exception {
        service.close();
        var shortStarted = new CountDownLatch(2);
        var releaseShort = new CountDownLatch(1);
        var bodyCalls = new AtomicInteger();
        service = new LocalizationService(
                MyBatisTestMappers.mapper(jdbc, LocalizationMapper.class),
                CommunityTestMappers.community(jdbc),
                        consultations,
                translator((kind, source) -> {
                    if (kind.equals("ARTICLE_BODY")) {
                        bodyCalls.incrementAndGet();
                        return Map.of("body", "Glucose 5.2 mmol/L");
                    }
                    shortStarted.countDown();
                    try {
                        if (!releaseShort.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Test did not release short jobs");
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(ex);
                    }
                    var output = new LinkedHashMap<String, String>();
                    source.forEach((key, value) -> output.put(key, "English"));
                    return output;
                }),
                new ObjectMapper());
        try {
            get(2, "ARTICLE_PREVIEW", "10");
            get(2, "PROFILE_NAME", "u1");
            assertTrue(shortStarted.await(2, TimeUnit.SECONDS));
            assertEquals("Glucose 5.2 mmol/L",
                    ready(2, "ARTICLE_BODY", "10").translated().get("body"));
            assertEquals(1, bodyCalls.get());
            assertEquals("PENDING", get(2, "ARTICLE_PREVIEW", "10").status());
            assertEquals("READY", get(3, "ARTICLE_BODY", "10").status());
            assertEquals(1, bodyCalls.get(), "Reading the cached body must not call the model again");
        } finally {
            releaseShort.countDown();
        }
    }

    @Test
    void cachesBySourceAndKeepsArticleAndNicknameOriginals() throws Exception {
        assertEquals("PENDING", get(2, "ARTICLE_PREVIEW", "10").status());
        var result = ready(2, "ARTICLE_PREVIEW", "10");
        assertEquals("文章甲", result.source().get("title"));
        assertEquals("English 文章甲", result.translated().get("title"));
        int before = calls.get();
        assertEquals(result.sourceHash(), get(3, "ARTICLE_PREVIEW", "10").sourceHash());
        assertEquals(before, calls.get());
        jdbc.update("UPDATE cms_news SET title='文章乙' WHERE id=10");
        var changed = ready(2, "ARTICLE_PREVIEW", "10");
        assertNotEquals(result.sourceHash(), changed.sourceHash());
        assertEquals(
                "文章乙", jdbc.queryForObject("SELECT title FROM cms_news WHERE id=10", String.class));
        var name = ready(2, "PROFILE_NAME", "u1");
        assertEquals("小林", name.source().get("nickname"));
        assertEquals(
                "小林",
                jdbc.queryForObject(
                        "SELECT nickname FROM user_profile WHERE user_id=1", String.class));
        jdbc.update("UPDATE user_profile SET nickname='小李' WHERE user_id=1");
        assertNotEquals(name.sourceHash(), ready(2, "PROFILE_NAME", "u1").sourceHash());
    }

    @Test
    void correctedPromptVersionDoesNotReuseOldFailedTranslations() throws Exception {
        String oldSource =
                new ObjectMapper()
                        .writeValueAsString(
                                new TreeMap<>(Map.of("title", "文章甲", "summary", "摘要甲")));
        var oldHashes = new ArrayList<String>();
        for (String version : List.of("en-v1:", "en-v2:")) {
            String oldHash =
                    HexFormat.of()
                            .formatHex(
                                    java.security.MessageDigest.getInstance("SHA-256")
                                            .digest(
                                                    (version + oldSource)
                                                            .getBytes(
                                                                    java.nio.charset
                                                                            .StandardCharsets
                                                                            .UTF_8)));
            oldHashes.add(oldHash);
            jdbc.update(
                    "INSERT INTO content_localization(kind,resource_id,source_hash,locale,status)"
                            + " VALUES('ARTICLE_PREVIEW','10',?,'en','FAILED')",
                    oldHash);
        }
        var result = ready(2, "ARTICLE_PREVIEW", "10");
        assertEquals(1, calls.get());
        for (String oldHash : oldHashes) {
            assertNotEquals(oldHash, result.sourceHash());
            assertEquals(
                    "FAILED",
                    jdbc.queryForObject(
                            "SELECT status FROM content_localization WHERE source_hash=?",
                            String.class,
                            oldHash));
        }
        assertEquals(
                "文章甲", jdbc.queryForObject("SELECT title FROM cms_news WHERE id=10", String.class));
    }

    @Test
    void failedShortTextBatchSplitsOnceAndKeepsHealthyArticlesReady() throws Exception {
        jdbc.update(
                "INSERT INTO cms_news(id,title,summary_text,content_body)"
                        + " VALUES(11,'文章乙','摘要乙','正文乙')");
        jdbc.update("INSERT INTO community_article VALUES(11,'PUBLISHED',1)");
        service.close();
        var count = new AtomicInteger();
        service =
                new LocalizationService(
                        MyBatisTestMappers.mapper(jdbc, LocalizationMapper.class),
                        CommunityTestMappers.community(jdbc),
                        consultations,
                        translator((kind, source) -> {
                            count.incrementAndGet();
                            if (source.containsKey("j0_title") || "文章甲".equals(source.get("title")))
                                throw new IllegalArgumentException("Untranslatable item");
                            return Map.of("title", "Healthy article", "summary", "Healthy summary");
                        }),
                        new ObjectMapper());
        var initial =
                service.localize(
                        2,
                        new Request(
                                List.of(
                                        new Item("ARTICLE_PREVIEW", "10"),
                                        new Item("ARTICLE_PREVIEW", "11")),
                                false));
        assertTrue(initial.stream().allMatch(result -> result.status().equals("PENDING")));
        assertEquals(
                "Healthy article", ready(2, "ARTICLE_PREVIEW", "11").translated().get("title"));
        assertEquals("FAILED", get(2, "ARTICLE_PREVIEW", "10").status());
        for (int n = 0; n < 5; n++) {
            assertEquals("READY", get(2, "ARTICLE_PREVIEW", "11").status());
            assertEquals("FAILED", get(2, "ARTICLE_PREVIEW", "10").status());
        }
        assertEquals(3, count.get());
        assertEquals(
                0,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM content_localization WHERE lease_token IS NOT NULL",
                        Integer.class));
        assertEquals(
                "文章乙", jdbc.queryForObject("SELECT title FROM cms_news WHERE id=11", String.class));
    }

    @Test
    void shutdownOfFailedBatchNeverStartsIndividualFallbacks() throws Exception {
        jdbc.update(
                "INSERT INTO cms_news(id,title,summary_text,content_body)"
                        + " VALUES(11,'文章乙','摘要乙','正文乙')");
        jdbc.update("INSERT INTO community_article VALUES(11,'PUBLISHED',1)");
        service.close();
        var entered = new CountDownLatch(1);
        var count = new AtomicInteger();
        service =
                new LocalizationService(
                        MyBatisTestMappers.mapper(jdbc, LocalizationMapper.class),
                        CommunityTestMappers.community(jdbc),
                        consultations,
                        translator((kind, source) -> {
                            count.incrementAndGet();
                            entered.countDown();
                            try {
                                new CountDownLatch(1).await();
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                            throw new IllegalStateException("Stopped");
                        }),
                        new ObjectMapper());
        service.localize(
                2,
                new Request(
                        List.of(
                                new Item("ARTICLE_PREVIEW", "10"),
                                new Item("ARTICLE_PREVIEW", "11")),
                        false));
        assertTrue(entered.await(1, TimeUnit.SECONDS));
        service.close();
        assertEquals(1, count.get());
        assertEquals(
                2,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM content_localization WHERE status='PENDING' AND"
                                + " lease_token IS NULL",
                        Integer.class));
    }

    @Test
    void cachedTranslationNeverBypassesVisibilityHiddenModerationOrDisabledAccount()
            throws Exception {
        ready(2, "ARTICLE_PREVIEW", "10");
        jdbc.update("INSERT INTO community_article_hidden VALUES(10,2)");
        var hidden = get(2, "ARTICLE_PREVIEW", "10");
        assertEquals("UNAVAILABLE", hidden.status());
        assertTrue(hidden.source().isEmpty());
        assertTrue(hidden.translated().isEmpty());
        assertEquals("", hidden.sourceHash());
        jdbc.update("INSERT INTO community_article_access VALUES(10,'PRIVATE')");
        assertEquals("UNAVAILABLE", get(3, "ARTICLE_PREVIEW", "10").status());
        assertEquals("READY", get(1, "ARTICLE_PREVIEW", "10").status());
        jdbc.update("UPDATE community_article SET state='PENDING_ADMIN' WHERE news_id=10");
        assertEquals("UNAVAILABLE", get(1, "ARTICLE_PREVIEW", "10").status());
        jdbc.update("UPDATE user_account SET account_status=0 WHERE id=2");
        assertThrows(BizException.class, () -> get(2, "PROFILE_NAME", "u1"));
    }

    @Test
    void publishedEditorialArticleCanTranslateWithoutAUserAuthorAndDisablingPublisherRevokesCache()
            throws Exception {
        jdbc.update("INSERT INTO community_blogger(id) VALUES(1)");
        jdbc.update("UPDATE community_article SET author_user_id=NULL WHERE news_id=10");
        assertEquals("READY", ready(2, "ARTICLE_PREVIEW", "10").status());
        assertEquals("READY", ready(2, "ARTICLE_BODY", "10").status());
        jdbc.update("UPDATE community_blogger SET enabled=0 WHERE id=1");
        assertEquals("UNAVAILABLE", get(2, "ARTICLE_PREVIEW", "10").status());
        assertEquals("UNAVAILABLE", get(2, "ARTICLE_BODY", "10").status());
    }

    @Test
    void friendsRequireCurrentMutualFollowEvenForAnExistingCache() throws Exception {
        jdbc.update("INSERT INTO community_article_access VALUES(10,'FRIENDS')");
        jdbc.update("INSERT INTO community_article_reader VALUES(10,2)");
        jdbc.update("INSERT INTO community_follow VALUES(1,'u2',1),(2,'u1',1)");
        ready(2, "ARTICLE_BODY", "10");
        jdbc.update("UPDATE community_follow SET following=0 WHERE follower_id=1");
        assertEquals("UNAVAILABLE", get(2, "ARTICLE_BODY", "10").status());
        assertEquals("UNAVAILABLE", get(3, "ARTICLE_BODY", "10").status());
    }

    @Test
    void generatedNamesAndAlreadyEnglishNamesDoNotCallAi() {
        assertEquals("User_abc123", get(1, "PROFILE_NAME", "u2").translated().get("nickname"));
        assertEquals("Alice", get(1, "PROFILE_NAME", "u3").translated().get("nickname"));
        assertEquals(0, calls.get());
        assertThrows(BizException.class, () -> get(1, "PROFILE_NAME", "1"));
        assertThrows(BizException.class, () -> get(1, "ARTICLE_BODY", "u1"));
        assertThrows(
                BizException.class,
                () ->
                        service.localize(
                                1,
                                new Request(
                                        List.of(
                                                new Item("ARTICLE_PREVIEW", "10"),
                                                new Item("PROFILE_NAME", "999")),
                                        false)));
        assertEquals(
                0, jdbc.queryForObject("SELECT COUNT(*) FROM content_localization", Integer.class));
    }

    @Test
    void repeatedPollsUseOneLeaseAndFailuresNeedExplicitRetry() throws Exception {
        service.close();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var count = new AtomicInteger();
        service =
                new LocalizationService(
                        MyBatisTestMappers.mapper(jdbc, LocalizationMapper.class),
                        CommunityTestMappers.community(jdbc),
                        consultations,
                        translator((kind, source) -> {
                            count.incrementAndGet();
                            started.countDown();
                            try {
                                release.await(2, TimeUnit.SECONDS);
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                            throw new IllegalStateException("Unavailable");
                        }),
                        new ObjectMapper());
        get(2, "ARTICLE_PREVIEW", "10");
        assertTrue(started.await(1, TimeUnit.SECONDS));
        for (int n = 0; n < 5; n++) get(2, "ARTICLE_PREVIEW", "10");
        assertEquals(1, count.get());
        release.countDown();
        for (int n = 0; n < 100 && !get(2, "ARTICLE_PREVIEW", "10").status().equals("FAILED"); n++)
            Thread.sleep(10);
        assertEquals("FAILED", get(2, "ARTICLE_PREVIEW", "10").status());
        assertEquals(1, count.get());
        // DATETIME(0) 可能把当前时刻舍入到下一秒，明确过期后再验证人工重试。
        jdbc.update(
                "UPDATE content_localization SET retry_after=?",
                java.time.LocalDateTime.now().minusSeconds(2));
        service.localize(2, request("ARTICLE_PREVIEW", "10", true));
        for (int n = 0; n < 100 && count.get() < 2; n++) Thread.sleep(10);
        assertEquals(2, count.get());
    }

    @Test
    void normalShutdownReleasesPendingJobsForImmediateRecovery() throws Exception {
        service.close();
        var entered = new CountDownLatch(1);
        service =
                new LocalizationService(
                        MyBatisTestMappers.mapper(jdbc, LocalizationMapper.class),
                        CommunityTestMappers.community(jdbc),
                        consultations,
                        translator((kind, source) -> {
                            entered.countDown();
                            try {
                                new CountDownLatch(1).await();
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                            throw new IllegalStateException("Stopped");
                        }),
                        new ObjectMapper());
        get(2, "ARTICLE_PREVIEW", "10");
        assertTrue(entered.await(1, TimeUnit.SECONDS));
        service.close();
        service =
                new LocalizationService(
                        MyBatisTestMappers.mapper(jdbc, LocalizationMapper.class),
                        CommunityTestMappers.community(jdbc),
                        consultations,
                        translator((kind, source) ->
                                Map.of("title", "Recovered title", "summary", "Recovered summary")),
                        new ObjectMapper());
        assertEquals(
                "Recovered title", ready(2, "ARTICLE_PREVIEW", "10").translated().get("title"));
    }

    @Test
    void saturatedQueueDefersInsteadOfFailing() throws Exception {
        service.close();
        service =
                new LocalizationService(
                        MyBatisTestMappers.mapper(jdbc, LocalizationMapper.class),
                        CommunityTestMappers.community(jdbc),
                        consultations,
                        translator((kind, source) -> Map.of("title", "T", "summary", "S")),
                        new ObjectMapper());
        // 把工作线程池关掉＝模拟「队列满」：execute 会抛 RejectedExecutionException。
        var field = LocalizationService.class.getDeclaredField("workers");
        field.setAccessible(true);
        ((java.util.concurrent.ThreadPoolExecutor) field.get(service)).shutdown();

        assertEquals("PENDING", get(2, "ARTICLE_PREVIEW", "10").status());

        assertEquals("PENDING",
                jdbc.queryForObject("SELECT status FROM content_localization", String.class));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM content_localization WHERE lease_token IS NOT NULL",
                Integer.class), "改约要清掉 token，否则心跳还会去续一条已经没人跑的租约");
        var until = jdbc.queryForObject("SELECT lease_until FROM content_localization",
                java.time.LocalDateTime.class);
        assertNotNull(until);
        assertTrue(until.isAfter(java.time.LocalDateTime.now()),
                "队列满应改约到几秒后，避免同一个请求循环反复认领、打空转");
        assertEquals(0, calls.get(), "排不上队不代表可以翻译，模型不该被调用");
    }

    @Test
    void leaseSweepClearsOnlyExpiredClaims() {
        var expired = java.time.LocalDateTime.now().minusSeconds(30);
        var fresh = java.time.LocalDateTime.now().plusSeconds(60);
        jdbc.update(
                "INSERT INTO content_localization(kind,resource_id,source_hash,locale,status,"
                        + "prompt_ver,lease_token,lease_until)"
                        + " VALUES('ARTICLE_PREVIEW','10','crashed','en','PENDING',"
                        + "'translation@v1','lease-crashed',?)", expired);
        jdbc.update(
                "INSERT INTO content_localization(kind,resource_id,source_hash,locale,status,"
                        + "prompt_ver,lease_token,lease_until)"
                        + " VALUES('ARTICLE_PREVIEW','10','alive','en','PENDING',"
                        + "'translation@v1','lease-alive',?)", fresh);

        service.sweepExpiredLeases();

        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM content_localization WHERE source_hash='crashed'", String.class));
        assertNull(jdbc.queryForObject(
                "SELECT lease_token FROM content_localization WHERE source_hash='crashed'",
                String.class), "崩溃进程留下的 token 必须清掉，行才能被下一次请求接手");
        assertEquals("lease-alive", jdbc.queryForObject(
                "SELECT lease_token FROM content_localization WHERE source_hash='alive'",
                String.class), "还在正常续租的行不能被误清");
    }
}
