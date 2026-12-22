package com.wellnessapp.service;

import com.wellnessapp.dto.mealpost.CreateMealPostRequest;
import com.wellnessapp.dto.mealpost.MealPostResponse;
import com.wellnessapp.dto.mealpost.MealHistoryPage;
import com.wellnessapp.entity.*;
import com.wellnessapp.exception.BadRequestException;
import com.wellnessapp.exception.ConflictException;
import com.wellnessapp.exception.NotFoundException;
import com.wellnessapp.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.*;
import java.math.RoundingMode;

@Service
@RequiredArgsConstructor
public class MealPostService {
    private final UserRepository users;
    private final MealRepository meals;
    private final MealPostRepository posts;
    private final MediaStorageService mediaStorage;
    private final MemberAccessService memberAccess;
    private final Clock clock;
    private final ZoneId applicationZoneId;
    private final WorkflowNotificationService notices;
    private final PlanService plans;
    private final com.wellnessapp.media.MealImagePolicy imagePolicy;
    private final org.springframework.transaction.PlatformTransactionManager transactions;
    @Transactional(readOnly = true)
    public java.util.List<MealPostResponse> history(String email) {
        var user = users.findByEmailIgnoreCase(email).orElseThrow();
        return posts.findByUserIdAndPostedAtLessThanOrderByPostedAtDesc(user.getId(), clock.instant().plusSeconds(1)).stream().map(this::response).toList();
    }

    @Transactional(readOnly = true)
    public java.util.List<MealPostResponse> timeline(String email) {
        var member = users.findByEmailIgnoreCase(email).orElseThrow();
        var today = LocalDate.now(clock.withZone(applicationZoneId));
        var start = today.atStartOfDay(applicationZoneId).toInstant();
        var end = today.plusDays(1).atStartOfDay(applicationZoneId).toInstant();
        var rows = new java.util.ArrayList<>(posts.findByUserIdAndPostedAtGreaterThanEqualAndPostedAtLessThanOrderByPostedAtDesc(
                member.getId(), start, end));
        if (rows.size() < 3) {
            rows.addAll(posts.firstHistoryPage(member.getId(), start,
                    org.springframework.data.domain.PageRequest.of(0, 3 - rows.size())));
        }
        return rows.stream().map(this::response).toList();
    }

    @Transactional(readOnly = true)
    public MealHistoryPage<MealPostResponse> historyPage(String email, int limit, Instant before, Long beforeId) {
        var member = users.findByEmailIgnoreCase(email).orElseThrow();
        return page(posts, member.getId(), clock.instant().plusSeconds(1), limit, before, beforeId, this::response);
    }

    static <T> MealHistoryPage<T> page(MealPostRepository repository, Long memberId, Instant end, int limit,
                                  Instant before, Long beforeId, java.util.function.Function<MealPost, T> map) {
        if (limit < 1 || limit > 100 || (before == null) != (beforeId == null)
                || (beforeId != null && (beforeId < 1 || !before.isBefore(end)))) {
            throw new BadRequestException("Invalid meal history cursor or page size");
        }
        var size = org.springframework.data.domain.PageRequest.of(0, limit + 1);
        var rows = before == null ? repository.firstHistoryPage(memberId, end, size)
                : repository.nextHistoryPage(memberId, before, beforeId, size);
        var items = rows.stream().limit(limit).map(map).toList();
        var last = rows.size() > limit ? rows.get(limit - 1) : null;
        return new MealHistoryPage<>(items, last == null ? null : new MealHistoryPage.Cursor(last.getPostedAt(), last.getId()));
    }

    public MealPostResponse create(String email, CreateMealPostRequest request, MultipartFile image) {
        var transaction = new org.springframework.transaction.support.TransactionTemplate(transactions);
        var existing = transaction.execute(status -> {
            var account = users.findByEmailIgnoreCase(email).orElseThrow(() -> new NotFoundException("Account not found"));
            if (account.getStatus() != User.Status.ACTIVE || account.getRole() != User.Role.USER)
                throw new BadRequestException("Only active members can create meal posts");
            return posts.findByUserIdAndClientRequestId(account.getId(), request.clientRequestId().trim()).map(this::response).orElse(null);
        });
        if (existing != null) return existing;
        var stored = mediaStorage.store(image);
        try { return transaction.execute(status -> createStored(email, request, stored)); }
        catch (RuntimeException error) {
            transaction.executeWithoutResult(status -> mediaStorage.deleteQuietly(stored.key()));
            throw error;
        }
    }
    private MealPostResponse createStored(String email, CreateMealPostRequest request, MediaStorageService.StoredMedia stored) {
        User user = users.findForUpdateByEmailIgnoreCase(email).orElseThrow(() -> new NotFoundException("Account not found"));
        if (user.getRole() != User.Role.USER || user.getStatus() != User.Status.ACTIVE) {
            throw new BadRequestException("Only active members can create meal posts");
        }

        String requestId = request.clientRequestId().trim();
        MealPost existing = posts.findByUserIdAndClientRequestId(user.getId(), requestId).orElse(null);
        if (existing != null) { mediaStorage.deleteQuietly(stored.key()); return response(existing); }
        boolean outsideFood = request.plannedMealId() == null;
        if (outsideFood && !"Outside food".equalsIgnoreCase(request.mealType().trim()))
            throw new BadRequestException("Choose an assigned meal or use Outside food");
        if (!outsideFood) plans.ensureDailyMeals(user.getId());

        Meal plannedMeal = null;
        if (request.plannedMealId() != null) {
            plannedMeal = meals.findByIdAndUserId(request.plannedMealId(), user.getId())
                    .orElseThrow(() -> new NotFoundException("Planned meal not found"));
            LocalDate today = LocalDate.now(clock.withZone(applicationZoneId));
            if (!plannedMeal.getMealDate().equals(today)) throw new BadRequestException("Only today's planned meals can be posted");
            if (posts.findByPlannedMealId(plannedMeal.getId()).isPresent()) {
                throw new ConflictException("This planned meal already has a post");
            }
        }

        // The assigned category is authoritative, including when a client edits the displayed name/type.
        String productType = outsideFood ? "Outside food" : plannedMeal.getType();
        String assignedName = plannedMeal == null ? request.mealName() : plannedMeal.getName();
        var assignedNutrition = HerbalifeCalories.nutrition(productType, assignedName);
        boolean product = HerbalifeCalories.isProduct(productType);
        var calories = product ? assignedNutrition.map(HerbalifeCalories.Nutrition::calories).orElse(java.math.BigDecimal.ZERO) : request.calories();
        // Assigned fixed values are authoritative. Unlisted products remain photo-only
        // check-ins with zero nutrition until their values are supplied.
        var protein = product ? assignedNutrition.map(HerbalifeCalories.Nutrition::protein).orElse(java.math.BigDecimal.ZERO) : request.proteinGrams();
        var carbs = product ? assignedNutrition.map(HerbalifeCalories.Nutrition::carbs).orElse(java.math.BigDecimal.ZERO) : request.carbsGrams();
        var fat = product ? assignedNutrition.map(HerbalifeCalories.Nutrition::fat).orElse(java.math.BigDecimal.ZERO) : request.fatGrams();
        var postedAt = clock.instant();
        var assetId = mediaStorage.attach(stored.key(), user.getId(), "MEAL", postedAt);
        MealPost post = posts.saveAndFlush(MealPost.builder()
                .user(user)
                .plannedMeal(plannedMeal)
                .mealType(productType.trim())
                .mealName(product ? assignedName.trim() : request.mealName().trim())
                .calories(calories)
                .proteinGrams(protein)
                .carbsGrams(carbs)
                .fatGrams(fat)
                .postedAt(postedAt)
                .mediaAssetId(assetId)
                .mediaKey(stored.key())
                .mediaOriginalName(stored.originalName())
                .mediaContentType(stored.contentType())
                .mediaSize(stored.size())
                .clientRequestId(requestId)
                .build());
        if (plannedMeal != null && !plannedMeal.isConsumed()) {
            plannedMeal.setConsumed(true);
            plannedMeal.setCalories(calories.setScale(0, RoundingMode.HALF_UP).intValueExact());
            plannedMeal.setProteinGrams(protein.setScale(0, RoundingMode.HALF_UP).intValueExact());
            meals.saveAndFlush(plannedMeal);
        }
        notices.admins(PushDelivery.Kind.MEAL_POST, "meal-post-" + post.getId(),
                user.getFullName() + " · " + post.getMealType(),
                "Review " + post.getMealName() + " in the member profile.");
        return response(post);

    }

    @Transactional(readOnly = true)
    public void checkImageAccess(String email, Long postId) {
        mediaStorage.checkReadable(authorizedPhoto(email, postId).getMediaKey());
    }

    private MealPost authorizedPhoto(String email, Long postId) {
        User viewer = users.findByEmailIgnoreCase(email).orElseThrow(() -> new NotFoundException("Meal photo not found"));
        MealPost post = posts.findById(postId).orElseThrow(() -> new NotFoundException("Meal photo not found"));
        if (!memberAccess.canReadMember(viewer, post.getUser().getId()) || !imagePolicy.available(post)) {
            throw new NotFoundException("Meal photo not found");
        }
        return post;
    }

    @Transactional(readOnly = true)
    public MediaDownload image(String email, Long postId) {
        var post = authorizedPhoto(email, postId);
        return new MediaDownload(
                mediaStorage.load(post.getMediaKey(), post.getMediaSize() == null ? 0 : post.getMediaSize()), post.getMediaContentType(), post.getMediaOriginalName(), post.getMediaSize() == null ? 0 : post.getMediaSize());
    }

    @Transactional
    public void delete(String email, Long postId) {
        User actor = users.findByEmailIgnoreCase(email).orElseThrow(() -> new NotFoundException("Meal post not found"));
        MealPost post = posts.findById(postId).orElseThrow(() -> new NotFoundException("Meal post not found"));
        if (actor.getRole() != User.Role.ADMIN && !actor.getId().equals(post.getUser().getId())) {
            throw new NotFoundException("Meal post not found");
        }
        Meal plannedMeal = post.getPlannedMeal();
        String mediaKey = post.getMediaKey();
        posts.delete(post);
        posts.flush();
        if (plannedMeal != null) {
            plannedMeal.setConsumed(false);
            meals.saveAndFlush(plannedMeal);
        }
        mediaStorage.deleteQuietly(mediaKey);
    }

    private MealPostResponse response(MealPost post) {
        return new MealPostResponse(
                post.getId(), post.getPlannedMeal() == null ? null : post.getPlannedMeal().getId(), post.getMealType(),
                post.getMealName(), post.getCalories(), post.getProteinGrams(), post.getCarbsGrams(), post.getFatGrams(),
                post.getPostedAt(), imagePolicy.imageUrl(post), post.getClientRequestId(), post.getMediaKey(), post.getMediaContentType(), post.getMediaSize(), imagePolicy.expiresAt(post), imagePolicy.available(post));
    }

    public record MediaDownload(Resource resource, String contentType, String originalName, long size) {}
}
