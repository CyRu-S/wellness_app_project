package com.wellnessapp.dto.admin;

import com.wellnessapp.dto.access.SharedMemberTodayResponse;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record AdminMemberJournalResponse(
        Member member,
        SharedMemberTodayResponse today,
        List<HistoryDay> history,
        List<HealthReport> healthReports,
        int retentionDays,
        com.wellnessapp.dto.mealpost.MealHistoryPage.Cursor historyNextCursor
) {
    public record Member(
            Long id,
            String name,
            String email,
            String status,
            String goal,
            String dietaryPreferences,
            Integer heightCm,
            Double weightKg,
            Integer age,
            Double bodyFatPercent,
            Double bmi,
            Instant lastBodyMetricsUpdatedAt,
            Integer waterGoalMl,
            String profileImageUrl
    ) {}

    public record HistoryDay(LocalDate date, List<HistoryPost> posts) {}

    public record HealthReport(
            Long id,
            Instant recordedAt,
            Integer heightCm,
            Double weightKg,
            Integer age,
            Double bodyFatPercent,
            String dietaryPreferences
    ) {}

    public record HistoryPost(
            Long postId,
            String type,
            String name,
            Instant postedAt,
            LocalDate date,
            String imageUrl,
            SharedMemberTodayResponse.Nutrition nutrition,
            Instant imageExpiresAt,
            boolean imageAvailable
    ) {}
}
