package com.threadfit.glucopilot.community.tag.mapper;

import static org.junit.jupiter.api.Assertions.*;

import com.threadfit.glucopilot.community.shared.support.CommunityTestMappers;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.UUID;

/** 使用真实MyBatis和隔离数据库验证SQL迁入XML后的筛选、历史关联和锁查询缓存行为。 */
class CommunityTagMapperXmlTest {
    private JdbcTemplate jdbc;
    private CommunityTagMapper mapper;
    private TransactionTemplate tx;

    @BeforeEach
    void setUp() {
        var source =
                new DriverManagerDataSource(
                        "jdbc:h2:mem:tag_xml_"
                                + UUID.randomUUID()
                                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                        "sa",
                        "");
        jdbc = new JdbcTemplate(source);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        jdbc.execute(
                "CREATE TABLE community_tag(id BIGINT AUTO_INCREMENT PRIMARY KEY,code"
                    + " VARCHAR(64),name VARCHAR(64),sort_no INT,enabled INT)");
        jdbc.execute("CREATE TABLE cms_news(id BIGINT PRIMARY KEY,is_deleted INT)");
        jdbc.execute("CREATE TABLE community_article_tag(news_id BIGINT,tag_id BIGINT)");
        mapper = CommunityTestMappers.mapper(jdbc, CommunityTagMapper.class);
    }

    @AfterEach
    void tearDown() {
        jdbc.execute("SHUTDOWN");
    }

    @Test
    void sourceEnabledFiltersLiteralSubstringAndPaginationRetainTheirOriginalMeaning() {
        mapper.insertTag("topic_one", "A_B", 2, 1);
        mapper.insertTag("custom_one", "ABC", 3, 1);
        mapper.insertTag("topic_two", "Other", 4, 0);
        assertEquals(3L, mapper.countTags(null, null, null));
        assertEquals(2L, mapper.countTags("", "OFFICIAL", null));
        assertEquals(1L, mapper.countTags("a", "USER", 1));
        assertEquals(1L, mapper.countTags("_", null, 1));
        assertEquals(0L, mapper.countTags("%", null, null));
        var page = mapper.selectTags(null, null, null, 1, 1);
        assertEquals(1, page.size());
        assertEquals("custom_one", page.getFirst().get("code"));
        assertEquals(1L, mapper.countTags(null, "OFFICIAL", 0));
    }

    @Test
    void metadataUpdatesAndDisablingDoNotDeleteArticleAssociations() {
        mapper.insertTag("topic_one", "Breakfast", 2, 1);
        Map<String, Object> row = mapper.selectTag("topic_one").getFirst();
        long id = ((Number) row.get("id")).longValue();
        jdbc.update("INSERT INTO cms_news VALUES(1,0),(2,1)");
        jdbc.update("INSERT INTO community_article_tag VALUES(1,?),(2,?)", id, id);
        assertEquals(
                1,
                ((Number) mapper.selectTag("topic_one").getFirst().get("article_count"))
                        .intValue());
        assertEquals("topic_one", mapper.selectByName("BREAKFAST").getFirst().get("code"));
        assertEquals(0L, mapper.countOtherName("breakfast", "topic_one"));
        mapper.insertTag("topic_two", "breakfast", 3, 1);
        assertEquals(1L, mapper.countOtherName("BREAKFAST", "topic_one"));
        assertEquals(1, mapper.updateTag("Updated", 5, 1, "topic_one"));
        assertEquals(1, mapper.disableTag("topic_one"));
        assertEquals("Updated", mapper.selectTag("topic_one").getFirst().get("name"));
        assertEquals(
                0, ((Number) mapper.selectTag("topic_one").getFirst().get("enabled")).intValue());
        assertEquals(
                2,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM community_article_tag WHERE tag_id=?",
                        Integer.class,
                        id));
    }

    @Test
    void lockQueryStillFlushesCachedReadsInsideTheSameTransaction() {
        mapper.insertTag("topic_one", "Breakfast", 2, 1);
        tx.executeWithoutResult(
                status -> {
                    assertEquals(1L, mapper.countTags(null, null, 1));
                    // JDBC写入与MyBatis共享事务，但不会自行清理MyBatis的会话查询缓存。
                    jdbc.update("UPDATE community_tag SET enabled=0 WHERE code='topic_one'");
                    assertEquals(1, mapper.lockTags().size());
                    assertEquals(0L, mapper.countTags(null, null, 1));
                    status.setRollbackOnly();
                });
        assertEquals(1L, mapper.countTags(null, null, 1));
    }
}
