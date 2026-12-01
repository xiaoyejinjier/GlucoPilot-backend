package com.threadfit.glucopilot.ai.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 知识库 PG 连接池的<b>持有者</b>——刻意<b>不是</b> {@code DataSource} 类型的 Bean。
 *
 * <h2>这个类为什么存在（踩过的坑）</h2>
 * Spring Boot 的 {@code DataSourceAutoConfiguration} 条件是
 * {@code @ConditionalOnMissingBean({DataSource.class, XADataSource.class})}。
 * 也就是说：<b>容器里只要出现第二个 {@code DataSource} 类型的 Bean，Boot 就不再创建主数据源</b>
 * （本项目的主数据源正是它按 {@code spring.datasource.url} 造出来的 Hikari）。
 * 第一次写成 {@code public HikariDataSource kbPgDataSource(...)} 时，启动直接死在：
 * <pre>
 * Error creating bean with name 'flywayInitializer': Unsupported Database: PostgreSQL 17.12
 * </pre>
 * ——Flyway 抓到的是「唯一剩下的那个」PG 连接池，于是拿 MySQL 的迁移脚本去 PG 上跑。
 *
 * <p>所以连接池被包一层：容器里是个普通对象，谁都看不见它是 JDBC DataSource，
 * 只有 {@code KbVectorStore} 拿它去构造 {@link JdbcTemplate}。</p>
 */
public final class KbPgPool implements AutoCloseable {

    private final HikariDataSource dataSource;

    public KbPgPool(HikariDataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * 供向量索引使用的小 {@link JdbcTemplate}：它只服务于几条手写 SQL，
     * 所以查询超时很短（毫秒级路径，3 秒没回来说明库有问题）。
     */
    public JdbcTemplate jdbcTemplate(int queryTimeoutSeconds) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.setQueryTimeout(queryTimeoutSeconds);
        return jdbc;
    }

    /** 池名，仅用于日志与排查。 */
    public String poolName() {
        return dataSource.getPoolName();
    }

    @Override
    public void close() {
        dataSource.close();
    }
}
