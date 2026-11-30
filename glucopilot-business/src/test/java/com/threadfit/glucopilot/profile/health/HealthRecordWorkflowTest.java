package com.threadfit.glucopilot.profile.health;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.threadfit.glucopilot.common.api.*;
import com.threadfit.glucopilot.common.enums.CodeEnum.*;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.file.entity.MediaFile;
import com.threadfit.glucopilot.file.service.MediaFileService;
import com.threadfit.glucopilot.file.storage.ObjectStorageService;
import com.threadfit.glucopilot.profile.health.dto.HealthRecordDtos.Save;
import com.threadfit.glucopilot.profile.health.mapper.HealthRecordMapper;
import com.threadfit.glucopilot.profile.health.service.HealthRecordService;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.*;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.context.annotation.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HealthRecordWorkflowTest {
    AnnotationConfigApplicationContext context;
    JdbcTemplate jdbc;
    HealthRecordService service;
    MediaFileService media;
    ObjectStorageService storage;

    @Configuration @EnableTransactionManagement
    static class Config {
        @Bean DataSource dataSource() { return new DriverManagerDataSource("jdbc:h2:mem:health_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", ""); }
        @Bean PlatformTransactionManager transactionManager(DataSource ds) { return new DataSourceTransactionManager(ds); }
        @Bean SqlSessionFactory factory(DataSource ds) {
            var config = new MybatisConfiguration();
            config.setMapUnderscoreToCamelCase(true);
            config.setEnvironment(new Environment("fixture", new SpringManagedTransactionFactory(), ds));
            config.addMapper(HealthRecordMapper.class);
            return new MybatisSqlSessionFactoryBuilder().build(config);
        }
        @Bean HealthRecordMapper mapper(SqlSessionFactory factory) { return new SqlSessionTemplate(factory).getMapper(HealthRecordMapper.class); }
        @Bean MediaFileService media() { return mock(MediaFileService.class); }
        @Bean ObjectStorageService storage() { return mock(ObjectStorageService.class); }
        @Bean HealthRecordService service(HealthRecordMapper m, MediaFileService media, ObjectStorageService storage) { return new HealthRecordService(m, media, storage); }
    }

    @BeforeEach void setup() throws Exception {
        context = new AnnotationConfigApplicationContext(Config.class);
        jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        service = context.getBean(HealthRecordService.class);
        media = context.getBean(MediaFileService.class);
        storage = context.getBean(ObjectStorageService.class);
        jdbc.execute("CREATE TABLE user_account (id BIGINT PRIMARY KEY)");
        jdbc.execute("INSERT INTO user_account VALUES (1),(2)");
        jdbc.execute("CREATE TABLE consultation_doctor (user_id BIGINT PRIMARY KEY, hospital VARCHAR(120), real_name VARCHAR(50))");
        jdbc.execute("INSERT INTO consultation_doctor VALUES (8, 'Fixture hospital', 'Fixture doctor')");
        jdbc.execute("CREATE TABLE consultation_request (id BIGINT PRIMARY KEY, patient_id BIGINT, doctor_user_id BIGINT, title VARCHAR(80), symptoms VARCHAR(3000), status VARCHAR(20), claimed_at DATETIME, created_at DATETIME)");
        var migration = new ClassPathResource("db/migration/V102__hospital_health_records.sql").getContentAsString(StandardCharsets.UTF_8);
        jdbc.execute(migration.substring(0, migration.indexOf("ALTER TABLE")).replace("ENGINE=InnoDB DEFAULT CHARSET=utf8mb4", ""));
        when(storage.provider()).thenReturn(StorageProvider.MINIO);
        when(storage.bucket()).thenReturn("fixture-bucket");
        when(media.findOwnedMedia(10L, 1L, MediaBizType.HOSPITAL_RECORD)).thenReturn(photo());
    }
    @AfterEach void close() { context.close(); }

    private MediaFile photo() {
        var photo = new MediaFile();
        photo.setId(10L); photo.setUserId(1L); photo.setBizType(10); photo.setMimeType("image/png");
        photo.setStorageProvider(1); photo.setBucketName("fixture-bucket"); photo.setStorageKey("10/fixture.png"); photo.setSizeBytes(3L);
        return photo;
    }
    private Save form(String key, LocalDate date) { return new Save(key, 10L, "Hospital visit", "Fixture hospital", "Fixture doctor", date, "Original document text"); }
    private void online(long id, long user, Long doctor, String date, String state) {
        jdbc.update("INSERT INTO consultation_request VALUES (?, ?, ?, ?, ?, ?, ?, ?)", id, user, doctor, "Online " + id, "Only patient description", state, doctor == null ? null : date, date);
    }

    @Test void mergesBothSourcesBeforePaginationAndFiltersOnlyOwnedAcceptedRequests() {
        online(1, 1, 8L, "2020-02-02 10:30:00", "REPORT_READY");
        online(2, 1, null, "2020-05-01 12:00:00", "WAITING");
        online(3, 2, 8L, "2020-06-01 12:00:00", "IN_PROGRESS");
        online(4, 1, 8L, "2020-01-01 12:00:00", "CLOSED");
        service.save(1, form("newer", LocalDate.of(2020, 3, 1)));
        service.save(1, form("older", LocalDate.of(2019, 12, 1)));
        var page = new PageQuery(); page.setPageSize(2);
        var first = service.list(1, "ALL", page);
        assertEquals(4, first.getTotal());
        assertEquals(List.of("HOSPITAL", "MINI"), first.getRecords().stream().map(r -> r.getSource()).toList());
        assertEquals("1", first.getRecords().get(1).getId());
        assertEquals("Only patient description", first.getRecords().get(1).getPreview());
        page.setPageNum(2);
        assertEquals(List.of("MINI", "HOSPITAL"), service.list(1, "ALL", page).getRecords().stream().map(r -> r.getSource()).toList());
        page.setPageNum(1);
        assertEquals(2, service.list(1, "MINI", page).getTotal());
        assertEquals(2, service.list(1, "HOSPITAL", page).getTotal());
        assertEquals(1, service.list(2, "ALL", page).getTotal());
    }

    @Test void sameDateOrderingIsStableAndHistoricalMissingClaimDateFallsBack() {
        online(1, 1, 8L, "2020-02-02 10:30:00", "IN_PROGRESS");
        online(2, 1, 8L, "2020-02-02 10:30:00", "IN_PROGRESS");
        jdbc.update("UPDATE consultation_request SET claimed_at=NULL WHERE id=2");
        assertEquals(List.of("2", "1"), service.list(1, "MINI", new PageQuery()).getRecords().stream().map(r -> r.getId()).toList());
        assertEquals(0, service.list(9, "ALL", new PageQuery()).getTotal());
        assertThrows(BizException.class, () -> service.list(1, "' OR 1=1", new PageQuery()));
    }

    @Test void repeatedSaveReturnsOriginalAndChangedPayloadIsConflict() {
        var form = form("retry", LocalDate.of(2020, 2, 1));
        var saved = service.save(1, form);
        assertEquals(saved.id(), service.save(1, form).id());
        var conflict = assertThrows(BizException.class, () -> service.save(1, form("retry", LocalDate.of(2020, 2, 2))));
        assertEquals(ErrorCode.CONFLICT, conflict.getErrorCode());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM hospital_health_record", Integer.class));
    }

    @Test void concurrentRetriesCreateOneRecord() throws Exception {
        var jobs = new ArrayList<Callable<String>>();
        for (int i = 0; i < 8; i++) jobs.add(() -> service.save(1, form("concurrent", LocalDate.of(2020, 2, 1))).id());
        try (var pool = Executors.newFixedThreadPool(4)) {
            var ids = new HashSet<String>();
            for (var job : pool.invokeAll(jobs)) ids.add(job.get());
            assertEquals(1, ids.size());
        }
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM hospital_health_record", Integer.class));
    }

    @Test void rejectsOtherUsersImagesAndRecordsAndInvalidDates() {
        var saved = service.save(1, form("owned", LocalDate.of(2020, 2, 1)));
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BizException.class, () -> service.detail(2, Long.parseLong(saved.id()))).getErrorCode());
        assertThrows(BizException.class, () -> service.save(2, form("foreign", LocalDate.of(2020, 2, 1))));
        assertThrows(BizException.class, () -> service.save(1, form("future", LocalDate.now().plusDays(5))));
        assertThrows(BizException.class, () -> service.save(1, form("old", LocalDate.of(1800, 1, 1))));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM hospital_health_record", Integer.class));
    }

    @Test void privateImageChecksStorageAndActualSizeAndPurgeKeepsOtherUsersData() {
        when(storage.objectSize("10/fixture.png")).thenReturn(3L);
        when(storage.getObject("10/fixture.png")).thenReturn(new byte[]{1, 2, 3});
        assertArrayEquals(new byte[]{1, 2, 3}, service.image(1, 10).bytes());
        when(storage.objectSize("10/fixture.png")).thenReturn(8L);
        assertThrows(BizException.class, () -> service.image(1, 10));
        var wrongBucket = photo(); wrongBucket.setBucketName("another");
        when(media.findOwnedMedia(10L, 1L, MediaBizType.HOSPITAL_RECORD)).thenReturn(wrongBucket);
        assertThrows(BizException.class, () -> service.ownedPhoto(1, 10));
        jdbc.update("INSERT INTO hospital_health_record (user_id,media_id,title,hospital,doctor_name,visit_date,record_text,client_request_id) VALUES (2,11,'Other','','','2020-01-01','private','keep')");
        context.getBean(HealthRecordMapper.class).purge(1);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM hospital_health_record WHERE user_id=2", Integer.class));
    }
}
