package com.wellnessapp.service;

import com.wellnessapp.dto.access.SharedMemberTodayResponse;
import com.wellnessapp.dto.admin.AdminMemberJournalResponse;
import com.wellnessapp.dto.mealpost.MealHistoryPage;
import com.wellnessapp.dto.admin.UpdateMemberWaterGoalRequest;
import com.wellnessapp.entity.MealPost;
import com.wellnessapp.entity.User;
import com.wellnessapp.entity.UserProfile;
import com.wellnessapp.exception.NotFoundException;
import com.wellnessapp.exception.BadRequestException;
import com.wellnessapp.repository.MealPostRepository;
import com.wellnessapp.repository.HealthProfileHistoryRepository;
import com.wellnessapp.repository.UserProfileRepository;
import com.wellnessapp.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.*;

@Service
@RequiredArgsConstructor
public class AdminMemberJournalService {
    private final com.wellnessapp.media.MediaProperties mediaSettings;
    private final com.wellnessapp.media.MealImagePolicy imagePolicy;

    private final UserRepository users;
    private final UserProfileRepository profiles;
    private final MealPostRepository mealPosts;
    private final HealthProfileHistoryRepository healthHistory;
    private final MemberAccessService memberAccess;
    private final Clock clock;
    private final ZoneId applicationZoneId;
    private final WeeklyAdherenceService adherence;

    @Transactional
    public AdminMemberJournalResponse get(Long memberId) { return get(memberId, null); }

    @Transactional
    public AdminMemberJournalResponse get(Long memberId, Integer historyLimit) {
        User member = users.findById(memberId)
                .filter(user -> user.getRole() == User.Role.USER)
                .orElseThrow(() -> new NotFoundException("Member not found"));
        UserProfile profile = profiles.findByUserId(memberId).orElse(null);

        LocalDate today = LocalDate.now(clock.withZone(applicationZoneId));
        Instant todayStart = today.atStartOfDay(applicationZoneId).toInstant();
        var historyPage = historyLimit == null
                ? new MealHistoryPage<>(
                        mealPosts.findByUserIdAndPostedAtLessThanOrderByPostedAtDesc(memberId, todayStart)
                                .stream().map(this::historyPost).toList(), null)
                : MealPostService.page(mealPosts, memberId, todayStart, historyLimit, null, null, this::historyPost);

        Map<LocalDate, List<AdminMemberJournalResponse.HistoryPost>> byDate = new LinkedHashMap<>();
        for (var post : historyPage.items()) {
            byDate.computeIfAbsent(post.date(), ignored -> new ArrayList<>()).add(post);
        }
        List<AdminMemberJournalResponse.HistoryDay> history = byDate.entrySet().stream()
                .map(entry -> new AdminMemberJournalResponse.HistoryDay(entry.getKey(), List.copyOf(entry.getValue())))
                .toList();

        return new AdminMemberJournalResponse(
                member(member, profile),
                memberAccess.adminMemberToday(memberId),
                history,
                healthHistory.findTop52ByUserIdOrderByRecordedAtDesc(memberId).stream()
                        .map(entry -> new AdminMemberJournalResponse.HealthReport(
                                entry.getId(), entry.getRecordedAt(), entry.getHeightCm(), entry.getWeightKg(),
                                entry.getAge(), entry.getBodyFatPercent(), entry.getDietaryPreferences()))
                        .toList(),
                mediaSettings.getRetentionDays(), historyPage.nextCursor());
    }

    @Transactional
    public AdminMemberJournalResponse getShared(String email, Long memberId) {
        return getShared(email, memberId, null);
    }

    @Transactional
    public AdminMemberJournalResponse getShared(String email, Long memberId, Integer historyLimit) {
        requireSharedAccess(email, memberId);
        return get(memberId, historyLimit);
    }

    @Transactional
    public AdminMemberJournalResponse.Member updateWaterGoal(Long memberId, UpdateMemberWaterGoalRequest request) {
        User member = users.lockById(memberId)
                .filter(user -> user.getRole() == User.Role.USER)
                .orElseThrow(() -> new NotFoundException("Member not found"));
        if (request.waterGoalMl() % 250 != 0) {
            throw new BadRequestException("Water goal must use 250 ml increments");
        }
        UserProfile profile = profiles.findByUserId(memberId)
                .orElseGet(() -> UserProfile.builder().user(member).build());
        profile.setWaterGoalMl(request.waterGoalMl());
        profile = profiles.save(profile);
        adherence.captureToday(memberId);
        return member(member, profile);
    }

    @Transactional(readOnly = true)
    public MealHistoryPage<AdminMemberJournalResponse.HistoryPost> historyPage(
            Long memberId, int limit, Instant before, Long beforeId) {
        users.findById(memberId).filter(user -> user.getRole() == User.Role.USER)
                .orElseThrow(() -> new NotFoundException("Member not found"));
        Instant today = LocalDate.now(clock.withZone(applicationZoneId)).atStartOfDay(applicationZoneId).toInstant();
        return MealPostService.page(mealPosts, memberId, today, limit, before, beforeId, this::historyPost);
    }

    @Transactional(readOnly = true)
    public MealHistoryPage<AdminMemberJournalResponse.HistoryPost> sharedHistoryPage(
            String email, Long memberId, int limit, Instant before, Long beforeId) {
        requireSharedAccess(email, memberId);
        return historyPage(memberId, limit, before, beforeId);
    }

    private void requireSharedAccess(String email, Long memberId) {
        var viewer = users.findByEmailIgnoreCase(email).orElseThrow(() -> new NotFoundException("Shared member not found"));
        if (!memberAccess.canReadMember(viewer, memberId)) throw new NotFoundException("Shared member not found");
    }

    private AdminMemberJournalResponse.Member member(User user, UserProfile profile) {
        Integer height = profile == null ? null : profile.getHeightCm();
        Double weight = profile == null ? null : profile.getWeightKg();
        return new AdminMemberJournalResponse.Member(
                user.getId(), user.getFullName(), user.getEmail(), user.getStatus().name(),
                profile == null ? null : profile.getGoal(),
                profile == null ? null : profile.getDietaryPreferences(),
                height, weight,
                profile == null ? null : profile.getAge(),
                profile == null ? null : profile.getBodyFatPercent(),
                bmi(height, weight),
                profile == null ? null : profile.getLastBodyMetricsUpdatedAt(),
                profile == null ? 2000 : profile.getWaterGoalMl(),
                profile != null && profile.getPhotoMediaKey() != null
                        ? "/api/admin/users/" + user.getId() + "/profile-photo"
                        : null);
    }

    private Double bmi(Integer heightCm, Double weightKg) {
        if (heightCm == null || heightCm <= 0 || weightKg == null || weightKg <= 0) return null;
        double heightMetres = heightCm / 100.0;
        return BigDecimal.valueOf(weightKg / (heightMetres * heightMetres))
                .setScale(1, RoundingMode.HALF_UP).doubleValue();
    }

    private AdminMemberJournalResponse.HistoryPost historyPost(MealPost post) {
        return new AdminMemberJournalResponse.HistoryPost(
                post.getId(), post.getMealType(), post.getMealName(), post.getPostedAt(),
                post.getPostedAt().atZone(applicationZoneId).toLocalDate(),
                imagePolicy.imageUrl(post),
                new SharedMemberTodayResponse.Nutrition(
                        post.getCalories(), post.getProteinGrams(), post.getCarbsGrams(), post.getFatGrams()), imagePolicy.expiresAt(post), imagePolicy.available(post));
    }
}
