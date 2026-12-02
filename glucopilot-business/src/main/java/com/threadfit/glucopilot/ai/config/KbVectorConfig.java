package com.threadfit.glucopilot.ai.config;

import com.threadfit.glucopilot.ai.business.kb.vector.InMemoryVectorStore;
import com.threadfit.glucopilot.ai.business.kb.vector.KbVectorStore;
import com.threadfit.glucopilot.ai.business.kb.vector.PgVectorStore;
import com.threadfit.glucopilot.ai.config.properties.AiKbProperties;
import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 知识库向量索引的装配：{@code pg}（pgvector）与 {@code memory}（进程内）二选一。
 *
 * <h2>为什么要一个独立的 DataSource</h2>
 * 向量在 PostgreSQL，业务在 MySQL——两个库、两套凭据、两套故障模式。共用 RuoYi 的 Druid
 * 数据源是不可能的（它连的是 MySQL）。所以这里自己 {@code new HikariDataSource}，
 * 池子刻意很小（默认 5）：检索是低频路径，而 PG 实例的 {@code max_connections} 只有 30。
 *
 * <h2>为什么连接池还要再包一层 {@link KbPgPool}</h2>
 * Boot 的 {@code DataSourceAutoConfiguration} 条件是 {@code @ConditionalOnMissingBean(DataSource.class)}。
 * 一旦这里暴露一个 {@code DataSource} 类型的 Bean，Boot 就<b>不再创建主数据源</b>，
 * 全应用只剩这个 PG 池——启动会死在 {@code flywayInitializer: Unsupported Database: PostgreSQL 17.12}
 * （拿 MySQL 的迁移脚本去 PG 上跑）。包装成普通对象后，容器里没有第二个 DataSource 候选。
 *
 * <h2>为什么不用 {@code spring-boot-starter-jdbc}</h2>
 * 它会带来 {@code DataSourceAutoConfiguration} / {@code JdbcTemplateAutoConfiguration}：
 * 前者在"容器里已有 DataSource"时后退，但后者会**无条件**注册一个 {@code JdbcTemplate}，
 * 于是项目里出现"两个 JdbcTemplate，谁都不是 @Primary"的局面——这正是我们要避免的
 * "多数据源脏"。{@code spring-jdbc} 与 HikariCP 本来就是 MyBatis starter 的传递依赖，
 * 直接用它们的类，不额外引自动装配。
 *
 * <h2>为什么连接失败不阻止启动</h2>
 * {@code initializationFailTimeout = -1}：知识库是可选能力。PG 挂了应该表现为
 * "检索不到、回答里明说未收录"，而不是整个应用起不来。可用性由
 * {@link KbVectorStore#available()} 在运行期探测（30 秒缓存）。
 */
@Slf4j
@Configuration
@ConditionalOnProperty(prefix = "ai.kb", name = "enabled", havingValue = "true")
public class KbVectorConfig {

    /** 单条 SQL 的上限：向量检索本身是毫秒级，3 秒还没回来说明库有问题，不如失败。 */
    private static final int QUERY_TIMEOUT_SECONDS = 3;

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "ai.kb.vector", name = "backend", havingValue = "pg")
    public KbPgPool kbPgPool(AiKbProperties properties) {
        AiKbProperties.Pg pg = properties.getVector().getPg();
        if (pg.getUrl() == null || pg.getUrl().isBlank()) {
            throw new IllegalStateException(
                    "ai.kb.vector.backend=pg 时必须配置 ai.kb.vector.pg.url");
        }
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setPoolName("kb-pgvector");
        dataSource.setJdbcUrl(pg.getUrl());
        dataSource.setUsername(pg.getUsername());
        dataSource.setPassword(pg.getPassword());
        dataSource.setMaximumPoolSize(Math.max(pg.getPoolSize(), 1));
        dataSource.setMinimumIdle(1);
        dataSource.setConnectionTimeout(Math.max(pg.getConnectionTimeoutMs(), 250));
        // 可选能力：向量库不可用时不要拖住启动，交给运行期 available() 判断
        dataSource.setInitializationFailTimeout(-1);
        log.info("知识库向量库连接：{}（池 {}，schema {}）", pg.getUrl(), pg.getPoolSize(), pg.getSchema());
        return new KbPgPool(dataSource);
    }

    @Bean
    @ConditionalOnProperty(prefix = "ai.kb.vector", name = "backend", havingValue = "pg")
    public KbVectorStore kbVectorStore(AiKbProperties properties, KbPgPool kbPgPool) {
        JdbcTemplate jdbc = kbPgPool.jdbcTemplate(QUERY_TIMEOUT_SECONDS);
        PgVectorStore store = new PgVectorStore(
                jdbc,
                properties.getVector().getPg().getSchema(),
                properties.getEmbed().getModel(),
                properties.getEmbed().getDim(),
                properties.getVector().getEfSearch());
        log.info("知识库向量索引：pgvector（{}），embedding 模型 {} / {} 维",
                properties.getVector().getPg().getSchema() + ".kb_chunk_vec",
                properties.getEmbed().getModel(), properties.getEmbed().getDim());
        // 启动期探一次：让运维在启动日志里就能看到"知识库检索到底能不能用"，
        // 而不是等第一个用户问问题、发现回答里全是"未收录"才去查。
        // 不可用不影响启动（initializationFailTimeout=-1），检索时按未命中处理。
        if (!store.available()) {
            log.warn("知识库向量索引当前不可用：检索将返回空结果（回答里会明说未收录），请检查 {} 是否可达",
                    properties.getVector().getPg().getUrl());
        }
        return store;
    }

    @Bean
    @ConditionalOnProperty(prefix = "ai.kb.vector", name = "backend",
            havingValue = "memory", matchIfMissing = true)
    public KbVectorStore kbVectorStoreInMemory() {
        log.warn("知识库向量索引：进程内实现（ai.kb.vector.backend=memory）——仅适用于单测与无 PG 环境，"
                + "重启即丢、不支持多实例");
        return new InMemoryVectorStore();
    }
}
