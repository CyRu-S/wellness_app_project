package com.wellnessapp.service;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Fixed nutrition per selected product; decorations and punctuation do not affect matching. */
public final class HerbalifeCalories {
    private HerbalifeCalories() {}
    public record Nutrition(BigDecimal calories, BigDecimal protein, BigDecimal carbs, BigDecimal fat, BigDecimal fibre,
            boolean macrosSpecified, boolean fibreSpecified) {
        private Nutrition add(Nutrition other) {
            return new Nutrition(calories.add(other.calories), protein.add(other.protein), carbs.add(other.carbs),
                    fat.add(other.fat), fibre.add(other.fibre), macrosSpecified || other.macrosSpecified,
                    fibreSpecified || other.fibreSpecified);
        }
    }

    private static Nutrition caloriesOnly(String calories) {
        return new Nutrition(new BigDecimal(calories), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, false, false);
    }

    private static final Map<String, Nutrition> VALUES = Map.of(
        "afresh", caloriesOnly("4"),
        "shake", new Nutrition(new BigDecimal("220"), new BigDecimal("29"), new BigDecimal("17"), new BigDecimal("4.36"),
                BigDecimal.ZERO, true, false),
        "zdrink", new Nutrition(new BigDecimal("3.52"), new BigDecimal("4.95"), BigDecimal.ZERO, BigDecimal.ZERO,
                new BigDecimal("6.7"), false, true),
        "hydrate", caloriesOnly("14"), "betaheart", caloriesOnly("47.5"),
        "rebuild", caloriesOnly("174.75"), "liftoff", caloriesOnly("13.39"));

    public static boolean isProduct(String type) {
        return type != null && Set.of("product", "herbalife", "herbalife product").contains(type.strip().toLowerCase(Locale.ROOT));
    }

    public static Optional<BigDecimal> find(String type, String name) {
        return nutrition(type, name).map(Nutrition::calories);
    }

    public static Optional<Nutrition> nutrition(String type, String name) {
        if (!isProduct(type) || name == null) return Optional.empty();
        String normalized = Normalizer.normalize(name, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        var matches = VALUES.entrySet().stream().filter(entry -> normalized.contains(entry.getKey())).toList();
        return matches.isEmpty() ? Optional.empty()
            : Optional.of(matches.stream().map(Map.Entry::getValue)
                    .reduce(new Nutrition(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                            BigDecimal.ZERO, false, false), Nutrition::add));
    }
}
