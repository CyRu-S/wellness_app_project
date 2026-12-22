package com.wellnessapp;

import com.wellnessapp.entity.MealPost;
import com.wellnessapp.entity.User;
import com.wellnessapp.dto.admin.UpdateMemberWaterGoalRequest;
import com.wellnessapp.exception.BadRequestException;
import com.wellnessapp.exception.NotFoundException;
import com.wellnessapp.repository.MealPostRepository;
import com.wellnessapp.repository.UserRepository;
import com.wellnessapp.service.AdminMemberJournalService;
import com.wellnessapp.service.DashboardService;
import com.wellnessapp.service.MealPostRetentionService;
import com.wellnessapp.service.MediaStorageService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties="app.media.legacy-purge-enabled=true")
@Transactional
class AdminMemberJournalIntegrationTests {
    @Autowired AdminMemberJournalService journals;
    @Autowired DashboardService dashboard;
    @Autowired MealPostRetentionService retention;
    @Autowired MealPostRepository posts;
    @Autowired UserRepository users;
    @Autowired MediaStorageService media;
    @Autowired Clock clock;
    @Autowired com.wellnessapp.service.MediaCleanupService cleanup;
    @Autowired ZoneId applicationZoneId;

    @Test
    void returnsOlderNutritionHistoryAndHidesExpiredPhotos() {
        User member = user("user@mr-care.app");
        LocalDate today = LocalDate.now(clock.withZone(applicationZoneId));
        MealPost yesterday = post(member, today.minusDays(1).atTime(8, 15).atZone(applicationZoneId).toInstant(), "journal-yesterday", true);
        post(member, today.minusDays(22).atTime(8, 15).atZone(applicationZoneId).toInstant(), "journal-expired", true);

        var journal = journals.get(member.getId());

        assertThat(journal.member().name()).isEqualTo("Aarav Mehta");
        assertThat(journal.member().heightCm()).isEqualTo(175);
        assertThat(journal.member().bmi()).isEqualTo(23.7);
        assertThat(journal.today().member().id()).isEqualTo(member.getId());
        assertThat(journal.retentionDays()).isEqualTo(7);
        assertThat(journal.history()).hasSize(2);
        assertThat(journal.history().getLast().posts().getFirst().imageUrl()).isNull();
        assertThat(journal.history().getLast().posts().getFirst().nutrition().calories()).isEqualByComparingTo("410");
        assertThat(journal.history().getFirst().date()).isEqualTo(today.minusDays(1));
        assertThat(journal.history().getFirst().posts()).extracting(item -> item.postId()).containsExactly(yesterday.getId());
    }

    @Test
    void journalPageUsesStableTiesAndKeepsOlderNutritionVisible() {
        User member = user("user@mr-care.app");
        Instant old = clock.instant().minus(Duration.ofDays(9)).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        var first = post(member, old, "old-first", true);
        var second = post(member, old, "old-second", true);
        var journal = journals.get(member.getId(), 1);
        var cursor = journal.historyNextCursor();
        assertThat(cursor.id()).isEqualTo(second.getId());
        assertThat(journal.history().getFirst().posts().getFirst().date()).isEqualTo(old.atZone(applicationZoneId).toLocalDate());
        var oldest = journals.historyPage(member.getId(), 1, cursor.postedAt(), cursor.id());
        assertThat(oldest.nextCursor()).isNull();
        assertThat(oldest.items()).singleElement().satisfies(item -> {
            assertThat(item.postId()).isEqualTo(first.getId());
            assertThat(item.imageAvailable()).isFalse();
            assertThat(item.nutrition().calories()).isEqualByComparingTo("410");
        });
    }

    @Test
    void rejectsUnknownAndAdministratorAccountsAsMembers() {
        assertThatThrownBy(() -> journals.get(999999L)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> journals.get(user("admin@mr-care.app").getId())).isInstanceOf(NotFoundException.class);
    }

    @Test
    void updatesTheMemberWaterGoalAndReflectsItInTheirDashboard() {
        User member = user("user@mr-care.app");

        var updated = journals.updateWaterGoal(member.getId(), new UpdateMemberWaterGoalRequest(2750));

        assertThat(updated.waterGoalMl()).isEqualTo(2750);
        assertThat(journals.get(member.getId()).member().waterGoalMl()).isEqualTo(2750);
        assertThat(dashboard.get(member.getEmail()).waterGoalMl()).isEqualTo(2750);
        assertThat(dashboard.get(member.getEmail()).waterTarget()).isEqualTo(11);
    }

    @Test
    void rejectsWaterGoalsThatAreNotInTwoHundredFiftyMillilitreSteps() {
        User member = user("user@mr-care.app");
        assertThatThrownBy(() -> journals.updateWaterGoal(member.getId(), new UpdateMemberWaterGoalRequest(2600)))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("250 ml");
    }

    @Test
    void retentionDeletesOnlyExpiredPhotosAndPreservesMealNutrition() {
        User member = user("kavya.menon@example.com");
        LocalDate today = LocalDate.now(clock.withZone(applicationZoneId));
        MealPost expired = post(member, today.minusDays(22).atTime(12, 0).atZone(applicationZoneId).toInstant(), "retention-expired", true);
        MealPost boundary = post(member, today.minusDays(6).atTime(0, 0).atZone(applicationZoneId).toInstant(), "retention-boundary", true);
        String expiredMediaKey = expired.getMediaKey();

        assertThat(retention.removeExpiredPosts()).isGreaterThanOrEqualTo(1);
        assertThat(posts.findById(expired.getId())).isPresent();
        assertThat(posts.findById(expired.getId()).orElseThrow().getMediaKey()).isNull();
        assertThat(posts.findById(expired.getId()).orElseThrow().getCalories()).isNotNull();
        assertThat(posts.findById(boundary.getId())).isPresent();
        assertThat(posts.findById(expired.getId()).orElseThrow().getLegacyMediaKey()).isEqualTo(expiredMediaKey);
        assertThat(journals.get(member.getId()).history().stream().flatMap(day -> day.posts().stream()).filter(post -> post.postId().equals(expired.getId())).findFirst().orElseThrow().imageAvailable()).isFalse();
    }

    @Test
    void missingMediaDoesNotPreventExpiredDatabaseCleanup() {
        User member = user("rohan.das@example.com");
        LocalDate today = LocalDate.now(clock.withZone(applicationZoneId));
        MealPost expired = posts.saveAndFlush(MealPost.builder()
                .user(member).mealType("Dinner").mealName("Missing media dinner")
                .calories(BigDecimal.valueOf(420)).proteinGrams(BigDecimal.valueOf(25)).carbsGrams(BigDecimal.valueOf(48)).fatGrams(BigDecimal.valueOf(13))
                .postedAt(today.minusDays(23).atTime(19, 0).atZone(applicationZoneId).toInstant())
                .mediaKey("missing-media-file.png").mediaOriginalName("missing.png")
                .mediaContentType("image/png").mediaSize(9L).clientRequestId("missing-media-retention").build());

        assertThatCode(() -> retention.removeExpiredPosts()).doesNotThrowAnyException();
        assertThat(posts.findById(expired.getId())).isPresent();
        assertThat(posts.findById(expired.getId()).orElseThrow().getMediaKey()).isNull();
        assertThat(posts.findById(expired.getId()).orElseThrow().getCalories()).isNotNull();
    }

    private MealPost post(User user, Instant postedAt, String requestId, boolean storedMedia) {
        String mediaKey;
        String originalName;
        String contentType;
        long size;
        if (storedMedia) {
            var stored = media.store(new MockMultipartFile(
                    "image", requestId + ".png", "image/png",
                    java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aX1sAAAAASUVORK5CYII=")));
            mediaKey = stored.key();
            originalName = stored.originalName();
            contentType = stored.contentType();
            size = stored.size();
        } else {
            mediaKey = requestId + ".png";
            originalName = mediaKey;
            contentType = "image/png";
            size = 9;
        }
        return posts.saveAndFlush(MealPost.builder()
                .user(user).mealType("Breakfast").mealName("Journal breakfast")
                .calories(BigDecimal.valueOf(410)).proteinGrams(BigDecimal.valueOf(24)).carbsGrams(BigDecimal.valueOf(55)).fatGrams(BigDecimal.valueOf(12))
                .postedAt(postedAt).mediaKey(mediaKey).mediaOriginalName(originalName)
                .mediaContentType(contentType).mediaSize(size).clientRequestId(requestId).build());
    }

    private User user(String email) {
        return users.findByEmailIgnoreCase(email).orElseThrow();
    }
}
