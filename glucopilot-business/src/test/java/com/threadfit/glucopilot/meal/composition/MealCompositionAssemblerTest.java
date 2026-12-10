package com.threadfit.glucopilot.meal.composition;

import com.threadfit.glucopilot.meal.composition.dto.MealCompositionDtos;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MealCompositionAssemblerTest {

    private static final CookAdjustRuleSet RULES = CookAdjustRuleSet.defaults();

    @Test
    void sameFoodInDifferentDishesAppearsOnceInCardsButInBothDishes() {
        List<MealCompositionAssembler.ItemRow> rows =
                List.of(
                        egg("鸡蛋羹", "蒸", "100", "2.8", "144.0"),
                        egg("韭菜鸡蛋", "炒", "100", "2.8", "144.0"),
                        row("韭菜", "韭菜鸡蛋", "炒", "80", "3.7", "20.0", "4.6", "25.0", "F:34", 34L, 2));

        MealCompositionDtos.Composition result = MealCompositionAssembler.assemble(rows, RULES, Map.of());

        assertEquals(2, result.getIngredientCards().size());
        assertEquals("鸡蛋", result.getIngredientCards().get(0).getFoodName());
        assertEquals(2, result.getDishes().size());
        MealCompositionDtos.DishNutrition eggDish = result.getDishes().get(0);
        assertEquals("鸡蛋羹", eggDish.getDishName());
        assertEquals(1, eggDish.getIngredients().size());
        MealCompositionDtos.DishNutrition stirFry = result.getDishes().get(1);
        assertEquals("韭菜鸡蛋", stirFry.getDishName());
        assertEquals(2, stirFry.getIngredients().size());
        assertEquals(0, new BigDecimal("6.5").compareTo(stirFry.getTotals().getCarbsG()));
    }

    @Test
    void stirFryAddsOilButNotToIngredients() {
        MealCompositionDtos.Composition result =
                MealCompositionAssembler.assemble(
                        List.of(egg("韭菜鸡蛋", "炒", "100", "2.8", "144.0")), RULES, Map.of());

        MealCompositionDtos.DishNutrition dish = result.getDishes().get(0);
        assertEquals(1, dish.getIngredients().size());
        assertNotNull(dish.getOil());
        assertEquals("COOKING_OIL", dish.getOil().getType());
        assertEquals(0, new BigDecimal("8.0").compareTo(dish.getOil().getWeightG()));
        assertEquals(0, new BigDecimal("72.0").compareTo(dish.getOil().getCaloriesKcal()));
        assertTrue(dish.getOil().getEstimated());
        assertEquals(0, new BigDecimal("216.0").compareTo(dish.getEstimatedTotals().getCaloriesKcal()));
        // 油只进热量，不进份量克重
        assertEquals(0, new BigDecimal("100.0").compareTo(dish.getEstimatedTotals().getWeightG()));
        assertEquals(0, new BigDecimal("216.0").compareTo(result.getEstimatedCaloriesKcal()));
    }

    @Test
    void steamedDishGetsWaterNoteWithoutOil() {
        MealCompositionDtos.Composition result =
                MealCompositionAssembler.assemble(
                        List.of(egg("鸡蛋羹", "蒸", "100", "2.8", "144.0")), RULES, Map.of());

        MealCompositionDtos.DishNutrition dish = result.getDishes().get(0);
        assertNull(dish.getOil());
        assertTrue(dish.getDilutedByWater());
        assertNotNull(dish.getNote());
        assertEquals(0, new BigDecimal("144.0").compareTo(dish.getEstimatedTotals().getCaloriesKcal()));
    }

    @Test
    void standaloneFoodWithoutDishNameBecomesOwnDish() {
        MealCompositionDtos.Composition result =
                MealCompositionAssembler.assemble(
                        List.of(egg(null, null, "150", "2.8", "144.0")), RULES, Map.of());

        MealCompositionDtos.DishNutrition dish = result.getDishes().get(0);
        assertTrue(dish.getDishKey().startsWith("item:"));
        assertEquals("鸡蛋", dish.getDishName());
        assertNull(dish.getCookMethod());
        assertNull(dish.getOil());
        assertFalse(dish.getDilutedByWater());
    }

    @Test
    void mixedCookMethodsPicksLargestOil() {
        MealCompositionDtos.Composition result =
                MealCompositionAssembler.assemble(
                        List.of(
                                egg("混合菜", "煎", "100", "2.8", "144.0"),
                                row("土豆", "混合菜", "炒", "100", "17.0", "77.0", "17.0", "77.0", "F:7", 7L, 1)),
                        RULES, Map.of());

        MealCompositionDtos.DishNutrition dish = result.getDishes().get(0);
        assertEquals("炒", dish.getCookMethod());
        assertEquals(0, new BigDecimal("8.0").compareTo(dish.getOil().getWeightG()));
    }

    @Test
    void missingValuesAreSkippedAndMarkedPartial() {
        MealCompositionDtos.Composition result =
                MealCompositionAssembler.assemble(
                        List.of(egg("鸡蛋羹", "蒸", "100", null, "144.0")), RULES, Map.of());

        MealCompositionDtos.DishNutrition dish = result.getDishes().get(0);
        assertTrue(dish.getPartial());
        assertNull(dish.getTotals().getCarbsG());
        assertTrue(result.getPartial());
        // 每 100g 仍可从快照/反算拿到
        assertEquals(0, new BigDecimal("2.8").compareTo(dish.getIngredients().get(0).getCarbsPer100g()));
    }

    @Test
    void legacyRowDerivesPer100gFromPortion() {
        List<MealCompositionAssembler.ItemRow> rows =
                List.of(
                        new MealCompositionAssembler.ItemRow(
                                "米饭", null, "MAIN", null,
                                new BigDecimal("150"), new BigDecimal("38.9"), new BigDecimal("174.0"),
                                null, null, null,
                                null, null, null, "UNKNOWN", null,
                                null, 0));

        MealCompositionDtos.Composition result = MealCompositionAssembler.assemble(rows, RULES, Map.of());

        MealCompositionDtos.IngredientCard card = result.getIngredientCards().get(0);
        assertEquals(0, new BigDecimal("25.9").compareTo(card.getCarbsPer100g()));
        assertEquals(0, new BigDecimal("116.0").compareTo(card.getCaloriesPer100g()));
        assertNull(card.getGiValue());
        assertTrue(card.getTags().isEmpty());
    }

    @Test
    void emptyItemsReturnEmptyComposition() {
        MealCompositionDtos.Composition result = MealCompositionAssembler.assemble(List.of(), null, Map.of());

        assertTrue(result.getIngredientCards().isEmpty());
        assertTrue(result.getDishes().isEmpty());
        assertFalse(result.getPartial());
        assertEquals("2026.12.1", result.getAdjustRuleVersion());
        assertNotNull(result.getNote());
    }

    private static MealCompositionAssembler.ItemRow egg(
            String dishName, String cookMethod, String weight, String carbsG, String calories) {
        return row(
                "鸡蛋", dishName, cookMethod, weight, carbsG, calories, "2.8", "144.0", "F:12", 12L, 2);
    }

    private static MealCompositionAssembler.ItemRow row(
            String foodName,
            String dishName,
            String cookMethod,
            String weight,
            String carbsG,
            String calories,
            String carbsPer100g,
            String caloriesPer100g,
            String ingredientKey,
            Long libraryFoodId,
            Integer categoryCode) {
        return new MealCompositionAssembler.ItemRow(
                foodName,
                dishName,
                "MAIN",
                cookMethod,
                dec(weight),
                dec(carbsG),
                dec(calories),
                dec(carbsPer100g),
                dec(caloriesPer100g),
                null,
                ingredientKey,
                libraryFoodId,
                categoryCode,
                "LIBRARY",
                "AVAILABLE",
                List.of("HIGH_FAT_PROTEIN"),
                0);
    }

    private static BigDecimal dec(String value) {
        return value == null ? null : new BigDecimal(value);
    }
}
