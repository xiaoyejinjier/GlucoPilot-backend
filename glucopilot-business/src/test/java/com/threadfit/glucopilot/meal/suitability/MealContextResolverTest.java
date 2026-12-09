package com.threadfit.glucopilot.meal.suitability;

import com.threadfit.glucopilot.glucose.entity.GlucoseRecord;
import com.threadfit.glucopilot.glucose.mapper.GlucoseRecordMapper;
import com.threadfit.glucopilot.meal.suitability.dto.MealSuitabilityDtos.MealContext;
import com.threadfit.glucopilot.meal.suitability.engine.MealStructureEngine;
import com.threadfit.glucopilot.meal.suitability.engine.MealStructureThresholds;
import com.threadfit.glucopilot.meal.suitability.service.MealContextResolver;
import com.threadfit.glucopilot.profile.health.entity.UserHealth;
import com.threadfit.glucopilot.profile.health.mapper.UserHealthMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 情境取数：餐次类型判定、餐前血糖只取同餐次、阈值按 diabetesType 取。
 * <p>重点锁住 {@code nodeCode=null} 不抛错（{@code Set.of(...).contains(null)} 会 NPE）。
 */
@ExtendWith(MockitoExtension.class)
class MealContextResolverTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 8);

    @Mock private UserHealthMapper healthMapper;
    @Mock private GlucoseRecordMapper glucoseRecordMapper;
    @InjectMocks private MealContextResolver resolver;

    @Test
    void nullNodeCodeTreatedAsMainMealWithoutGlucose() {
        when(healthMapper.selectOne(any())).thenReturn(null);

        MealContext context = resolver.resolve(1L, null, DAY, MealStructureThresholds.defaults());

        assertEquals(MealStructureEngine.MEAL_TYPE_MAIN, context.getMealType());
        assertNull(context.getPreMealGlucose());
        assertEquals(new BigDecimal("7.0"), context.getGlucoseWarnThreshold());
        assertEquals(new BigDecimal("10.0"), context.getGlucoseHighThreshold());
        org.junit.jupiter.api.Assertions.assertTrue(context.getGlucoseThresholdPendingReview());
    }

    @Test
    void breakfastReadsBeforeBreakfastGlucose() {
        UserHealth health = new UserHealth();
        health.setDiabetesType(3);
        when(healthMapper.selectOne(any())).thenReturn(health);
        GlucoseRecord record = new GlucoseRecord();
        record.setGlucoseValue(new BigDecimal("8.6"));
        when(glucoseRecordMapper.selectOne(any())).thenReturn(record);

        MealContext context = resolver.resolve(1L, "breakfast", DAY, MealStructureThresholds.defaults());

        assertEquals(MealStructureEngine.MEAL_TYPE_MAIN, context.getMealType());
        assertEquals(new BigDecimal("8.6"), context.getPreMealGlucose());
        assertEquals(3, context.getDiabetesType());
    }

    @Test
    void snackNodeSkipsGlucoseLookup() {
        when(healthMapper.selectOne(any())).thenReturn(null);

        MealContext context = resolver.resolve(1L, "after_lunch", DAY, MealStructureThresholds.defaults());

        assertEquals(MealStructureEngine.MEAL_TYPE_SNACK, context.getMealType());
        assertNull(context.getPreMealGlucose());
    }
}
