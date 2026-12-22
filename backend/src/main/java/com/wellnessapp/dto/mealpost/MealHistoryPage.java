package com.wellnessapp.dto.mealpost;

import java.time.Instant;
import java.util.List;

public record MealHistoryPage<T>(List<T> items, Cursor nextCursor) {
    public record Cursor(Instant postedAt, Long id) {}
}
