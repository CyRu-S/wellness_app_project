package com.wellnessapp.service;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class HerbalifeCaloriesTests {
    @Test void productNamesMatchInsideDecoratedAdminTextWithExactDecimals() {
        Map.of("Afresh", "4", "Shake", "220", "Z-Drink", "3.52", "Hydrate", "14", "Beta heart", "47.5", "Rebuild", "174.75", "Liftoff", "13.39")
            .forEach((name, calories) -> assertEquals(0, new BigDecimal(calories).compareTo(
                HerbalifeCalories.find("Herbalife product", "🌿 Morning " + name.toUpperCase() + " 🥤 serving").orElseThrow())));
        assertEquals(0, new BigDecimal("47.5").compareTo(HerbalifeCalories.find("PRODUCT", "Beta💚heart").orElseThrow()));
        assertEquals(0, new BigDecimal("13.39").compareTo(HerbalifeCalories.find("herbalife", "Lift-off 🚀").orElseThrow()));
    }

    @Test void combinedProductsAreAddedOnceEach() {
        assertEquals(0, new BigDecimal("237.39").compareTo(
            HerbalifeCalories.find("product", "Shake + Afresh + Liftoff + Shake").orElseThrow()));
    }

    @Test void shakeUsesTheSpecifiedCompleteNutrition() {
        var nutrition = HerbalifeCalories.nutrition("Herbalife product", "Dinner shake").orElseThrow();
        assertEquals(0, new BigDecimal("220").compareTo(nutrition.calories()));
        assertEquals(0, new BigDecimal("29").compareTo(nutrition.protein()));
        assertEquals(0, new BigDecimal("17").compareTo(nutrition.carbs()));
        assertEquals(0, new BigDecimal("4.36").compareTo(nutrition.fat()));
        assertTrue(nutrition.macrosSpecified());
        assertFalse(nutrition.fibreSpecified());
    }

    @Test void oneLitreZDrinkUsesTheSpecifiedProteinAndFibre() {
        var nutrition = HerbalifeCalories.nutrition("Herbalife product", "1 litre Z-Drink").orElseThrow();
        assertEquals(0, new BigDecimal("3.52").compareTo(nutrition.calories()));
        assertEquals(0, new BigDecimal("4.95").compareTo(nutrition.protein()));
        assertEquals(0, new BigDecimal("6.7").compareTo(nutrition.fibre()));
        assertFalse(nutrition.macrosSpecified());
        assertTrue(nutrition.fibreSpecified());
    }

    @Test void ordinaryMealsAndUnlistedProductsAreNotOverridden() {
        assertTrue(HerbalifeCalories.find("Breakfast", "Banana shake").isEmpty());
        assertTrue(HerbalifeCalories.find("product", "Other supplement").isEmpty());
        assertTrue(HerbalifeCalories.find(null, "Afresh").isEmpty());
    }
}
