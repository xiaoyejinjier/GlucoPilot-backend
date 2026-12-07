package com.threadfit.glucopilot.statistics.monthly.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.threadfit.glucopilot.glucose.device.service.GlucoseDeviceQueryService;
import com.threadfit.glucopilot.glucose.entity.GlucoseRecord;
import com.threadfit.glucopilot.meal.entity.MealRecord;
import com.threadfit.glucopilot.meal.service.MealRecordService;
import com.threadfit.glucopilot.statistics.dto.StatisticsDtos;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@ExtendWith(MockitoExtension.class)
class MonthlyStatisticsServiceTest {

    @Mock private GlucoseDeviceQueryService glucoseDeviceQueryService;
    @Mock private MealRecordService mealRecordService;

    @InjectMocks private MonthlyStatisticsService service;

    @Test
    void calendarLevelsFollowRecordCount() {
        when(glucoseDeviceQueryService.listLatestByDeviceAsRecords(eq(1L), any(), any(), eq(null)))
                .thenReturn(septemberGlucoseRecords());
        when(mealRecordService.listRange(eq(1L), any(), any())).thenReturn(septemberMealRecords());

        StatisticsDtos.CalendarView calendar = service.calendar(1L, 2026, 9);

        Map<Integer, String> levelByDay =
                calendar.getDays().stream()
                        .collect(
                                Collectors.toMap(
                                        StatisticsDtos.CalendarDay::getDay,
                                        StatisticsDtos.CalendarDay::getLevel));
        assertEquals("c", levelByDay.get(1));
        assertEquals("b", levelByDay.get(2));
        assertEquals("a", levelByDay.get(3));
    }

    @Test
    void monthStatsUsesGlucoseAndMeals() {
        when(glucoseDeviceQueryService.listLatestByDeviceAsRecords(eq(1L), any(), any(), eq(null)))
                .thenReturn(septemberGlucoseRecords());
        when(mealRecordService.listRange(eq(1L), any(), any())).thenReturn(septemberMealRecords());

        StatisticsDtos.MonthStats stats = service.monthStats(1L, 2026, 9);
        assertEquals(3, stats.getRecordDays());
        assertEquals(15, stats.getTotalRecords());
        assertEquals(new BigDecimal("5.5"), stats.getMinValue());
        assertEquals(new BigDecimal("6.4"), stats.getMaxValue());
    }

    private static List<GlucoseRecord> septemberGlucoseRecords() {
        List<GlucoseRecord> rows = new ArrayList<>();
        rows.add(glucose(LocalDate.of(2026, 9, 1), "5.6"));
        rows.add(glucose(LocalDate.of(2026, 9, 1), "6.1"));
        rows.add(glucose(LocalDate.of(2026, 9, 2), "5.8"));
        rows.add(glucose(LocalDate.of(2026, 9, 2), "6.2"));
        rows.add(glucose(LocalDate.of(2026, 9, 2), "6.4"));
        rows.add(glucose(LocalDate.of(2026, 9, 3), "5.5"));
        rows.add(glucose(LocalDate.of(2026, 9, 3), "5.7"));
        rows.add(glucose(LocalDate.of(2026, 9, 3), "5.9"));
        rows.add(glucose(LocalDate.of(2026, 9, 3), "6.0"));
        return rows;
    }

    private static List<MealRecord> septemberMealRecords() {
        List<MealRecord> meals = new ArrayList<>();
        meals.add(meal(LocalDate.of(2026, 9, 1)));
        meals.add(meal(LocalDate.of(2026, 9, 2)));
        meals.add(meal(LocalDate.of(2026, 9, 2)));
        meals.add(meal(LocalDate.of(2026, 9, 3)));
        meals.add(meal(LocalDate.of(2026, 9, 3)));
        meals.add(meal(LocalDate.of(2026, 9, 3)));
        return meals;
    }

    private static GlucoseRecord glucose(LocalDate date, String value) {
        GlucoseRecord row = new GlucoseRecord();
        row.setUserId(1L);
        row.setRecordDate(date);
        row.setNodeCode("before_breakfast");
        row.setGlucoseValue(new BigDecimal(value));
        return row;
    }

    private static MealRecord meal(LocalDate date) {
        MealRecord meal = new MealRecord();
        meal.setUserId(1L);
        meal.setRecordDate(date);
        meal.setNodeCode("breakfast");
        return meal;
    }
}
