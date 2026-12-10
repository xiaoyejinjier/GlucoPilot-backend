package com.threadfit.glucopilot.device.service;

import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.common.mybatis.MyBatisTestMappers;
import com.threadfit.glucopilot.device.dto.VitalDtos;
import com.threadfit.glucopilot.device.entity.UserDevice;
import com.threadfit.glucopilot.device.mapper.HealthVitalRecordMapper;
import com.threadfit.glucopilot.device.mapper.UserDeviceMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

/** 使用真实Mapper XML和隔离H2验证用户/日期隔离、设备主源、周聚合及抽样，不连接业务库。 */
class VitalTrendServiceTest {
    private static final long USER = 7L;
    private static final long DEVICE = 9007199254740993L;
    private final LocalDate date = LocalDate.now().minusDays(1);
    private JdbcTemplate jdbc;
    private VitalTrendService service;
    private UserDeviceMapper devices;
    private long sequence;

    @BeforeEach
    void setup() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:vital_trend_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("CREATE TABLE health_vital_record (id BIGINT PRIMARY KEY, user_id BIGINT, device_id BIGINT, "
                + "record_date DATE, recorded_at TIMESTAMP, metric_type VARCHAR(16), is_primary INT, is_deleted INT, "
                + "systolic DECIMAL(8,2), diastolic DECIMAL(8,2), hr_bpm DECIMAL(8,2), spo2_pct DECIMAL(8,2), "
                + "weight_kg DECIMAL(8,2), sleep_total_min INT)");
        devices = mock(UserDeviceMapper.class);
        UserDevice first = device(DEVICE, USER), second = device(12L, USER);
        when(devices.selectById(DEVICE)).thenReturn(first);
        when(devices.selectById(12L)).thenReturn(second);
        when(devices.selectBatchIds(anyCollection())).thenReturn(List.of(first, second));
        service = new VitalTrendService(MyBatisTestMappers.mapper(jdbc, HealthVitalRecordMapper.class), devices);
    }

    @Test
    void actualXmlExcludesOtherUsersDeletedAndCrossDayMeasurements() {
        insert(USER, DEVICE, "HR", 70, null, 0, date.atTime(8, 0));
        insert(USER, DEVICE, "HR", 75, null, 1, date.atTime(9, 0));
        insert(8L, DEVICE, "HR", 999, null, 1, date.atTime(10, 0));
        long deleted = insert(USER, DEVICE, "HR", 888, null, 0, date.atTime(11, 0));
        jdbc.update("UPDATE health_vital_record SET is_deleted=1 WHERE id=?", deleted);
        insert(USER, DEVICE, "HR", 777, null, 0, date.minusDays(1).atTime(8, 0));
        var metric = metric(service.trends(USER, date, null), "HR");
        assertEquals(2, metric.sampleCount());
        assertEquals("9007199254740993", metric.deviceId());
        assertEquals(70, metric.points().getFirst().value().intValue());
        assertEquals(75, metric.points().getLast().value().intValue());
    }

    @Test
    void eachMetricKeepsItsPrimaryDeviceEvenWhenAnotherDeviceHasNewerSamples() {
        insert(USER, DEVICE, "HR", 70, null, 0, date.atTime(7, 0));
        insert(USER, DEVICE, "HR", 72, null, 1, date.atTime(8, 0));
        insert(USER, 12L, "HR", 100, null, 0, date.atTime(10, 0));
        insert(USER, 12L, "BP", 125, 80, 1, date.atTime(8, 0));
        var response = service.trends(USER, date, null);
        assertEquals(2, metric(response, "HR").points().size());
        var bp = metric(response, "BP");
        assertEquals("12", bp.deviceId());
        assertEquals(125, bp.points().getFirst().value().intValue());
        assertEquals(80, bp.points().getFirst().secondaryValue().intValue());
    }

    @Test
    void explicitDeviceDoesNotFallBackToOtherDeviceWhenEmpty() {
        insert(USER, DEVICE, "HR", 70, null, 1, date.atTime(8, 0));
        var response = service.trends(USER, date, 12L);
        assertEquals("12", response.selectedDeviceId());
        assertEquals(5, response.metrics().size());
        assertTrue(response.metrics().stream().allMatch(item -> item.points().isEmpty()));
    }

    @Test
    void otherUsersDeviceAndInvalidQueryAreRejected() {
        when(devices.selectById(99L)).thenReturn(device(99L, 8L));
        assertThrows(BizException.class, () -> service.trends(USER, date, 99L));
        assertThrows(BizException.class, () -> service.trends(USER, null, null));
        assertThrows(BizException.class, () -> service.trends(USER, LocalDate.now().plusDays(1), null));
        assertThrows(BizException.class, () -> service.trends(USER, date, -1L));
        assertThrows(BizException.class, () -> service.trends(USER, date, date.minusDays(1), date, null));
        assertThrows(BizException.class, () -> service.trends(USER, null, date, null, null));
        assertThrows(BizException.class, () -> service.trends(USER, null, date.minusDays(7), date, null));
    }

    @Test
    void zeroSleepAndSingleMeasurementRemainRealValues() {
        insert(USER, DEVICE, "SLEEP", 0, null, 0, date.atTime(6, 0));
        insert(USER, DEVICE, "SLEEP", 450, null, 1, date.atTime(8, 0));
        insert(USER, DEVICE, "WEIGHT", 65, null, 1, date.atTime(9, 0));
        var response = service.trends(USER, date, null);
        var sleep = metric(response, "SLEEP");
        assertEquals("h", sleep.unit());
        assertEquals(0, sleep.points().getFirst().value().signum());
        assertEquals(7.5, sleep.points().getLast().value().doubleValue());
        assertEquals(1, metric(response, "WEIGHT").points().size());
    }

    @Test
    void largeSeriesIsBoundedAndRetainsFirstAndLastTrueMeasurements() {
        for (int i = 0; i <= 1000; i++) {
            insert(USER, DEVICE, "HR", 60 + i % 20, null, i == 1000 ? 1 : 0, date.atStartOfDay().plusSeconds(i * 30L));
        }
        var metric = metric(service.trends(USER, date, null), "HR");
        assertEquals(1001, metric.sampleCount());
        assertEquals(240, metric.points().size());
        assertEquals(date.atStartOfDay(), metric.points().getFirst().recordedAt());
        assertEquals(date.atStartOfDay().plusSeconds(30000), metric.points().getLast().recordedAt());
    }

    @Test
    void rangeQueryAggregatesOnePointPerDayWithoutPaddingMissingDays() {
        LocalDate start = date.minusDays(3);
        LocalDate end = date;
        insert(USER, DEVICE, "HR", 70, null, 1, start.atTime(8, 0));
        insert(USER, DEVICE, "HR", 71, null, 0, start.atTime(18, 0));
        insert(USER, DEVICE, "HR", 80, null, 1, end.atTime(9, 0));
        insert(USER, DEVICE, "HR", 82, null, 0, end.atTime(20, 0));
        var response = service.trends(USER, null, start, end, null);
        assertEquals(start, response.startDate());
        assertEquals(end, response.endDate());
        assertEquals(end, response.date());
        var hr = metric(response, "HR");
        assertEquals(2, hr.points().size());
        assertEquals(start.atStartOfDay(), hr.points().getFirst().recordedAt());
        assertEquals(71, hr.points().getFirst().value().intValue());
        assertEquals(end.atStartOfDay(), hr.points().getLast().recordedAt());
        assertEquals(82, hr.points().getLast().value().intValue());
    }

    private long insert(long user, long device, String type, int value, Integer secondary, int primary, LocalDateTime at) {
        long id = ++sequence;
        jdbc.update("INSERT INTO health_vital_record VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)", id, user, device,
                at.toLocalDate(), at, type, primary, 0, "BP".equals(type) ? value : null, secondary,
                "HR".equals(type) ? value : null, "SPO2".equals(type) ? value : null,
                "WEIGHT".equals(type) ? value : null, "SLEEP".equals(type) ? value : null);
        return id;
    }

    private static VitalDtos.MetricTrend metric(VitalDtos.TrendResponse response, String type) {
        return response.metrics().stream().filter(item -> item.metricType().equals(type)).findFirst().orElseThrow();
    }

    private static UserDevice device(long id, long user) {
        UserDevice device = new UserDevice();
        device.setId(id); device.setUserId(user); device.setDeviceName("device-" + id);
        return device;
    }
}
