package com.wellnessapp;

import tools.jackson.databind.*;
import com.wellnessapp.dto.plan.SaveMealPlanRequest;
import com.wellnessapp.entity.*;
import com.wellnessapp.exception.BadRequestException;
import com.wellnessapp.repository.*;
import com.wellnessapp.security.JwtTokenProvider;
import com.wellnessapp.service.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"app.demo.seed-enabled=false", "spring.datasource.url=jdbc:h2:mem:workflows;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE"})
@AutoConfigureMockMvc @Transactional
class PersistentWorkflowIntegrationTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired UserProfileRepository profiles;
    @Autowired MealRepository meals;
    @Autowired PlanRepository planRepository;
    @Autowired PlanItemRepository planItems;
    @Autowired MealPostRepository posts;
    @Autowired MissedEventRepository missed;
    @Autowired NotificationRepository notifications;
    @Autowired WaterLogRepository water;
    @Autowired ActivitySessionRepository activities;
    @Autowired jakarta.persistence.EntityManager entityManager;
    @Autowired NotificationService notificationService;
    @Autowired JwtTokenProvider tokens;
    @Autowired PlanService plans;
    @Autowired MemberAccessService memberAccess;
    @Autowired ReminderService reminders;
    @MockitoBean Clock clock;
    @MockitoBean PasswordResetMailService mail;
    Map<String, String> verificationCodes = new HashMap<>();
    private final ZoneId zone = ZoneId.of("Asia/Kolkata");
    private final byte[] png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aX1sAAAAASUVORK5CYII=");
    @BeforeEach void time() {
        setTime("2026-09-05T04:30:00Z");
        verificationCodes.clear();
        doAnswer(call -> { verificationCodes.put(call.getArgument(0), call.getArgument(2)); return null; })
                .when(mail).sendVerificationOtp(anyString(), anyString(), anyString(), anyLong());
    }
    void setTime(String time) { var fixed = Clock.fixed(Instant.parse(time), zone); when(clock.instant()).thenReturn(fixed.instant()); when(clock.withZone(zone)).thenReturn(fixed); }
    String admin() { return "Bearer " + tokens.generate("admin@mr-care.app", "ROLE_ADMIN"); }
    String token(User u) { return "Bearer " + tokens.generate(u.getEmail(), "ROLE_USER"); }
    Map<String, Object> registration(String email) { return Map.of("name", "Test Member", "email", email, "password", "MemberPass123!", "age", 28, "heightCm", 174, "weightKg", 72.4, "goal", "Wellness", "notes", "Vegetarian"); }
    User register(String email) throws Exception {
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(registration(email))))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDING")).andExpect(jsonPath("$.token").isEmpty());
        mvc.perform(post("/api/auth/verify-email").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("email", email, "otp", verificationCodes.get(email)))))
                .andExpect(status().isOk());
        return users.findByEmailIgnoreCase(email).orElseThrow();
    }
    User approve(String email) throws Exception {
        var user = register(email);
        mvc.perform(patch("/api/admin/users/{id}/approval", user.getId()).header("Authorization", admin()).contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"APPROVE\"}"))
                .andExpect(status().isNoContent());
        return user;
    }
    void plan(User u) {
        plans.save(u.getId(), new SaveMealPlanRequest("Daily balance", List.of(new SaveMealPlanRequest.Item("Breakfast", "Oats", LocalTime.of(8, 0), 400, 20, List.of("Oats", "Milk"), null))));
    }

    @Test void startsWithOnlyAdminAndEmptyWorkspace() throws Exception {
        assertThat(users.findAll()).hasSize(1);
        mvc.perform(get("/api/admin/workspace").header("Authorization", admin())).andExpect(status().isOk())
                .andExpect(jsonPath("$.members").isEmpty()).andExpect(jsonPath("$.approvals").isEmpty())
                .andExpect(jsonPath("$.attention").isEmpty()).andExpect(jsonPath("$.summary.mealLogsToday").value(0))
                .andExpect(jsonPath("$.mealInsights.ranges.TODAY.series").isEmpty());
    }

    @Test void adminInboxKeepsOnlyTodaysNotifications() {
        User admin = users.findByEmailIgnoreCase("admin@mr-care.app").orElseThrow();
        NotificationEvent yesterday = notifications.save(NotificationEvent.builder().user(admin).title("Yesterday")
                .body("Old admin notice").scheduledAt(Instant.parse("2026-09-04T04:30:00Z")).build());
        NotificationEvent today = notifications.save(NotificationEvent.builder().user(admin).title("Today")
                .body("Current admin notice").scheduledAt(Instant.parse("2026-09-05T04:30:00Z")).build());

        assertThat(notificationService.list(admin.getEmail())).extracting(NotificationEvent::getId)
                .containsExactly(today.getId());
        // Cleanup runs on the scheduler; opening the inbox is read-only.
        assertThat(notifications.findById(yesterday.getId())).isPresent();
        notificationService.removeExpiredAdminNotifications();
        assertThat(notifications.findById(yesterday.getId())).isEmpty();
    }

    @Test void registrationRequiresApprovalAndApprovedMemberStartsEmpty() throws Exception {
        var user = register("approval@example.com");
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"approval@example.com\",\"password\":\"MemberPass123!\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/dashboard").header("Authorization", token(user))).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/workspace").header("Authorization", admin())).andExpect(jsonPath("$.approvals.length()").value(1));
        mvc.perform(patch("/api/admin/users/{id}/approval", user.getId()).header("Authorization", admin()).contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"APPROVE\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/dashboard").header("Authorization", token(user))).andExpect(status().isOk())
                .andExpect(jsonPath("$.completion").value(0)).andExpect(jsonPath("$.calories").value(0)).andExpect(jsonPath("$.protein").value(0))
                .andExpect(jsonPath("$.waterGlasses").value(0)).andExpect(jsonPath("$.streak").value(0)).andExpect(jsonPath("$.activeMinutes").value(0));
        mvc.perform(get("/api/meals/today").header("Authorization", token(user))).andExpect(jsonPath("$").isEmpty());
        mvc.perform(get("/api/activities").header("Authorization", token(user))).andExpect(jsonPath("$").isEmpty());
        mvc.perform(get("/api/shared-members").header("Authorization", token(user))).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/profile").header("Authorization", token(user))).andExpect(jsonPath("$.age").value(28));
        mvc.perform(get("/api/admin/workspace").header("Authorization", token(user))).andExpect(status().isForbidden());
    }

    @Test void newMemberMustVerifyEmailBeforeAdminCanApprove() throws Exception {
        String email = "unverified@example.com";
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(registration(email)))).andExpect(status().isCreated());
        var user = users.findByEmailIgnoreCase(email).orElseThrow();
        assertThat(user.getEmailVerifiedAt()).isNull();
        mvc.perform(get("/api/admin/workspace").header("Authorization", admin()))
                .andExpect(jsonPath("$.approvals").isEmpty());
        mvc.perform(get("/api/admin/members").header("Authorization", admin()))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        mvc.perform(get("/api/admin/approvals").header("Authorization", admin()))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        mvc.perform(patch("/api/admin/users/{id}/approval", user.getId()).header("Authorization", admin())
                .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"APPROVE\"}"))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/auth/verify-email").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("email", email, "otp",
                        verificationCodes.get(email).equals("000000") ? "111111" : "000000"))))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/auth/verify-email").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("email", email, "otp", verificationCodes.get(email)))))
                .andExpect(status().isOk());
        mvc.perform(get("/api/admin/workspace").header("Authorization", admin()))
                .andExpect(jsonPath("$.approvals.length()").value(1));
        mvc.perform(get("/api/admin/approvals").header("Authorization", admin()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].name").value("Test Member"));
        mvc.perform(patch("/api/admin/users/{id}/approval", user.getId()).header("Authorization", admin())
                .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"APPROVE\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"unverified@example.com\",\"password\":\"MemberPass123!\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.token").isNotEmpty());
        mvc.perform(get("/api/admin/members").header("Authorization", admin()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].name").value("Test Member"));
    }

    @Test void storesRegistrationPhotoInDatabaseAndProtectsIt() throws Exception {
        var metadata = new MockMultipartFile("profile", "", "text/plain", json.writeValueAsBytes(registration("photo@example.com")));
        mvc.perform(multipart("/api/auth/register").file(metadata).file(new MockMultipartFile("image", "profile.png", "image/png", png)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.token").isEmpty());
        var user = users.findByEmailIgnoreCase("photo@example.com").orElseThrow();
        mvc.perform(get("/api/admin/users/{id}/profile-photo", user.getId()).header("Authorization", admin())).andExpect(status().isOk()).andExpect(content().contentType("image/jpeg"));
        user.setEmailVerifiedAt(Instant.now()); user.setStatus(User.Status.ACTIVE); users.saveAndFlush(user);
        mvc.perform(get("/api/profile/photo").header("Authorization", token(user))).andExpect(status().isOk()).andExpect(content().contentType("image/jpeg"));
        mvc.perform(get("/api/profile/photo")).andExpect(status().isUnauthorized());
    }

    @Test void dietPlanRepeatsWithoutDuplicateMealsAndResetsNextDay() throws Exception {
        var user = approve("plan@example.com"); plan(user);
        plans.ensureDailyMeals(user.getId()); plans.ensureDailyMeals(user.getId());
        var today = meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 5));
        assertThat(today).hasSize(1); today.getFirst().setConsumed(true); meals.saveAndFlush(today.getFirst());
        setTime("2026-09-06T04:30:00Z");
        plans.ensureDailyMeals(user.getId());
        assertThat(meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 6))).hasSize(1).allMatch(m -> !m.isConsumed());
        assertThat(meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 5))).hasSize(1).allMatch(Meal::isConsumed);
    }

    @Test void addingDinnerKeepsAnAlreadyLoggedAfternoonMealWithoutDuplicatingIt() throws Exception {
        var user = approve("plan-edit@example.com");
        plans.save(user.getId(), new SaveMealPlanRequest("Daily", List.of(
                new SaveMealPlanRequest.Item("Snack", "Fruit", LocalTime.of(17, 0), 120, 2, List.of(), null))));
        var afternoon = meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 5)).getFirst();
        afternoon.setConsumed(true); meals.saveAndFlush(afternoon);
        Long originalId = afternoon.getPlanItem().getId();
        plans.save(user.getId(), new SaveMealPlanRequest("Daily", List.of(
                new SaveMealPlanRequest.Item("Snack", "Fruit", LocalTime.of(17, 0), 120, 2, List.of(), originalId),
                new SaveMealPlanRequest.Item("Dinner", "Rice", LocalTime.of(20, 0), 440, 15, List.of(), null))));
        var today = meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 5));
        assertThat(today).hasSize(2);
        assertThat(today.stream().filter(m -> m.getMealTime().equals(LocalTime.of(17, 0))).toList())
                .singleElement().satisfies(m -> { assertThat(m.getId()).isEqualTo(afternoon.getId()); assertThat(m.isConsumed()).isTrue(); });
        plans.ensureDailyMeals(user.getId());
        assertThat(meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 5))).hasSize(2);
        setTime("2026-09-06T04:30:00Z");
        plans.ensureDailyMeals(user.getId());
        assertThat(meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 6))).hasSize(2);
    }

    @Test void deletingPostedMealKeepsTodaysEntryAndRemovesItFromTomorrow() throws Exception {
        var user = approve("plan-remove@example.com");
        plans.save(user.getId(), new SaveMealPlanRequest("Daily", List.of(
                new SaveMealPlanRequest.Item("Breakfast", "Oats", LocalTime.of(8, 0), 400, 20, List.of(), null),
                new SaveMealPlanRequest.Item("Dinner", "Rice", LocalTime.of(20, 0), 440, 15, List.of(), null))));
        var breakfast = meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 5)).getFirst();
        var dinner = meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 5)).getLast();
        var metadata = new MockMultipartFile("metadata", "", "text/plain", json.writeValueAsBytes(Map.of(
                "plannedMealId", breakfast.getId(), "mealType", "Breakfast", "mealName", "Oats", "calories", 400,
                "proteinGrams", 20, "carbsGrams", 50, "fatGrams", 10, "clientRequestId", "removed-slot-post")));
        mvc.perform(multipart("/api/meal-posts").file(metadata).file(new MockMultipartFile("image", "meal.png", "image/png", png))
                .header("Authorization", token(user))).andExpect(status().isCreated());

        plans.save(user.getId(), new SaveMealPlanRequest("Daily", List.of(
                new SaveMealPlanRequest.Item("Dinner", "Rice", LocalTime.of(20, 0), 440, 15, List.of(), dinner.getPlanItem().getId()))));

        mvc.perform(get("/api/meals/today").header("Authorization", token(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].name").value("Oats"))
                .andExpect(jsonPath("$[0].consumed").value(true));
        assertThat(posts.findByPlannedMealId(breakfast.getId())).isPresent();
        assertThat(plans.today(user.getEmail()).items()).hasSize(2).anyMatch(item -> item.title().equals("Oats") && item.completed());
        assertThat((List<?>) plans.memberPlan(user.getId()).get("items")).hasSize(1);
        mvc.perform(get("/api/meal-posts").header("Authorization", token(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].mealName").value("Oats"));
        assertThatThrownBy(() -> plans.save(user.getId(), new SaveMealPlanRequest("Daily", List.of(
                new SaveMealPlanRequest.Item("Breakfast", "Eggs", LocalTime.of(8, 0), 300, 20, List.of(), null),
                new SaveMealPlanRequest.Item("Snack", "Fruit", LocalTime.of(8, 0), 120, 2, List.of(), null)))))
                .isInstanceOf(BadRequestException.class).hasMessage("Only one meal can be scheduled at the same time");
        // Removing the final unposted item is allowed and takes effect immediately.
        setTime("2026-09-05T15:00:00Z");
        reminders.refresh();
        assertThat(missed.findBySourceKey("meal-" + dinner.getId())).isPresent().get().extracting(MissedEvent::isResolved).isEqualTo(false);
        mvc.perform(put("/api/admin/plans/members/" + user.getId()).header("Authorization", admin())
                .contentType(MediaType.APPLICATION_JSON).content("{\"planName\":\"Daily\",\"items\":[]}"))
                .andExpect(status().isOk());
        entityManager.flush(); entityManager.clear();
        assertThat(missed.findBySourceKey("meal-" + dinner.getId())).isPresent().get().extracting(MissedEvent::isResolved).isEqualTo(true);
        mvc.perform(get("/api/meals/today").header("Authorization", token(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("Oats"));
        setTime("2026-09-05T18:30:00Z"); // Midnight in the application timezone.
        mvc.perform(get("/api/meals/today").header("Authorization", token(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        assertThat(plans.today(user.getEmail()).items()).isEmpty();
        assertThat(posts.findByPlannedMealId(breakfast.getId())).isPresent();
    }

    @Test void dailyReadsRemoveLegacyUnpostedMealsMissingFromTheAdminPlanForEveryMember() throws Exception {
        for (String email : List.of("stale-first@example.com", "stale-second@example.com")) {
            var user = approve(email); plan(user);
            var breakfast = meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 5)).getFirst();
            plans.save(user.getId(), new SaveMealPlanRequest("Daily", List.of(
                    new SaveMealPlanRequest.Item("Breakfast", "Oats", LocalTime.of(8, 0), 400, 20, List.of(), breakfast.getPlanItem().getId()),
                    new SaveMealPlanRequest.Item("Healthy habit", "Sleep", LocalTime.of(22, 0), 0, 0, List.of(), null, "HEALTHY_HABIT", "Rest"))));
            var stale = meals.saveAndFlush(Meal.builder().user(user).type("Snack").name("Sleep")
                    .mealDate(LocalDate.of(2026, 9, 5)).mealTime(LocalTime.of(10, 0)).build());
            missed.saveAndFlush(MissedEvent.builder().user(user).sourceKey("meal-" + stale.getId())
                    .itemType("Meals").itemTitle("Snack check-in is overdue").missedAt(clock.instant()).build());
            mvc.perform(get("/api/meals/today").header("Authorization", token(user)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].name").value("Oats"));
            assertThat(meals.findById(stale.getId())).isEmpty();
            assertThat(missed.findBySourceKey("meal-" + stale.getId())).get().extracting(MissedEvent::isResolved).isEqualTo(true);
            assertThat(plans.today(email).items()).extracting(com.wellnessapp.dto.plan.PlanResponse.Item::title).containsExactly("Oats", "Sleep");
            assertThat(plans.scheduledTasks(user.getId())).singleElement().extracting(PlanItem::getTitle).isEqualTo("Sleep");
            plans.ensureDailyMeals(user.getId());
            assertThat(meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 5))).hasSize(1);
        }
    }

    @Test void inactivePlanSlotsDisappearButPostedEvidenceStaysTodayAndNeverRecurs() throws Exception {
        var user = approve("replaced-plan@example.com"); plan(user);
        var breakfast = meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 5)).getFirst();
        posts.saveAndFlush(mealPost(user, breakfast, clock.instant(), "old-plan-evidence"));
        // Also repairs older inconsistent consumed flags when photo evidence exists.
        breakfast.setConsumed(false); meals.saveAndFlush(breakfast);
        var oldPlan = breakfast.getPlanItem().getPlan();
        oldPlan.setActive(false); planRepository.saveAndFlush(oldPlan);
        var oldItem = planItems.saveAndFlush(PlanItem.builder().plan(oldPlan).type(PlanItem.Type.MEAL)
                .mealType("Snack").title("Sleep").detail("Snack").scheduledTime(LocalTime.of(10, 0)).build());
        var stale = meals.saveAndFlush(Meal.builder().user(user).planItem(oldItem).type("Snack").name("Sleep")
                .mealDate(LocalDate.of(2026, 9, 5)).mealTime(LocalTime.of(10, 0)).build());
        mvc.perform(get("/api/meals/today").header("Authorization", token(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("Oats")).andExpect(jsonPath("$[0].consumed").value(true));
        assertThat(meals.findById(stale.getId())).isEmpty();
        assertThat(breakfast.getPlanItem()).isNull();
        assertThat(posts.findByPlannedMealId(breakfast.getId())).isPresent();
        plans.save(user.getId(), new SaveMealPlanRequest("New plan", List.of(
                new SaveMealPlanRequest.Item("Dinner", "Rice", LocalTime.of(20, 0), 440, 15, List.of(), null))));
        setTime("2026-09-05T18:30:00Z");
        mvc.perform(get("/api/meals/today").header("Authorization", token(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("Rice")).andExpect(jsonPath("$[0].consumed").value(false));
        assertThat(posts.findByPlannedMealId(breakfast.getId())).isPresent();
    }

    @Test void staleClientsCannotPostAnUnassignedLegacyMeal() throws Exception {
        var user = approve("stale-post@example.com"); plan(user);
        var stale = meals.saveAndFlush(Meal.builder().user(user).type("Snack").name("Sleep")
                .mealDate(LocalDate.of(2026, 9, 5)).mealTime(LocalTime.of(10, 0)).build());
        var metadata = new MockMultipartFile("metadata", "", "text/plain", json.writeValueAsBytes(Map.of(
                "plannedMealId", stale.getId(), "mealType", "Snack", "mealName", "Sleep", "calories", 0,
                "proteinGrams", 0, "carbsGrams", 0, "fatGrams", 0, "clientRequestId", "stale-plan-photo")));
        mvc.perform(multipart("/api/meal-posts").file(metadata).file(new MockMultipartFile("image", "meal.png", "image/png", png))
                .header("Authorization", token(user))).andExpect(status().isNotFound());
        assertThat(posts.findByUserIdAndClientRequestId(user.getId(), "stale-plan-photo")).isEmpty();
    }

    @Test void outsideFoodPostsFitBetweenPlannedSlotsWithoutCompletingOrChangingThePlan() throws Exception {
        var user = approve("outside-food@example.com");
        plans.save(user.getId(), new SaveMealPlanRequest("Daily", List.of(
                new SaveMealPlanRequest.Item("Breakfast", "Oats", LocalTime.of(8, 0), 400, 20, List.of(), null),
                new SaveMealPlanRequest.Item("Dinner", "Rice", LocalTime.of(20, 0), 440, 15, List.of(), null))));
        var initial = memberAccess.adminMemberToday(user.getId());
        var metadata = new MockMultipartFile("metadata", "", "text/plain", json.writeValueAsBytes(Map.of(
                "mealType", "Outside food", "mealName", "Pizza", "calories", 450,
                "proteinGrams", 15, "carbsGrams", 60, "fatGrams", 17, "clientRequestId", "outside-photo")));
        for (int i = 0; i < 2; i++) mvc.perform(multipart("/api/meal-posts").file(metadata)
                        .file(new MockMultipartFile("image", "meal.png", "image/png", png)).header("Authorization", token(user)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.mealType").value("Outside food"))
                .andExpect(jsonPath("$.plannedMealId").isEmpty()).andExpect(jsonPath("$.calories").value(450));
        var snapshot = memberAccess.adminMemberToday(user.getId());
        assertThat(snapshot.meals()).extracting(com.wellnessapp.dto.access.SharedMemberTodayResponse.MealEntry::name)
                .containsExactly("Oats", "Pizza", "Rice");
        assertThat(snapshot.summary().plannedMeals()).isEqualTo(2);
        assertThat(snapshot.summary().completedMeals()).isZero();
        assertThat(snapshot.summary().completionPercentage()).isEqualTo(initial.summary().completionPercentage());
        assertThat(snapshot.summary().calories()).isEqualByComparingTo("450");
        assertThat(snapshot.summary().mealPosts()).isEqualTo(1);
        assertThat((List<?>) plans.memberPlan(user.getId()).get("items")).hasSize(2);
        assertThat(meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 5)))
                .hasSize(2).allMatch(meal -> !meal.isConsumed());
        // A planned breakfast posted late keeps its scheduled position in the timeline.
        var breakfast = meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 5)).getFirst();
        breakfast.setConsumed(true); meals.saveAndFlush(breakfast);
        posts.saveAndFlush(mealPost(user, breakfast, clock.instant().plusSeconds(4 * 3600), "late-breakfast"));
        assertThat(memberAccess.adminMemberToday(user.getId()).meals())
                .extracting(com.wellnessapp.dto.access.SharedMemberTodayResponse.MealEntry::name).containsExactly("Oats", "Pizza", "Rice");
        plans.save(user.getId(), new SaveMealPlanRequest("Daily", List.of()));
        assertThat(memberAccess.adminMemberToday(user.getId()).meals())
                .extracting(com.wellnessapp.dto.access.SharedMemberTodayResponse.MealEntry::name).containsExactly("Oats", "Pizza");
        setTime("2026-09-05T18:30:00Z");
        assertThat(memberAccess.adminMemberToday(user.getId()).meals()).isEmpty();
        assertThat(posts.findByUserIdAndClientRequestId(user.getId(), "outside-photo")).isPresent();
    }

    @Test void activeMembersCanPostOutsideFoodWithoutAnAssignedPlanButCannotInventOtherUnassignedSlots() throws Exception {
        var user = approve("outside-no-plan@example.com");
        for (String type : List.of("Outside food", "Herbalife product", "Lunch")) {
            var metadata = new MockMultipartFile("metadata", "", "text/plain", json.writeValueAsBytes(Map.of(
                    "mealType", type, "mealName", "Mango shake", "calories", 350,
                    "proteinGrams", 8, "carbsGrams", 60, "fatGrams", 10, "clientRequestId", "unassigned-" + type)));
            mvc.perform(multipart("/api/meal-posts").file(metadata).file(new MockMultipartFile("image", "meal.png", "image/png", png))
                    .header("Authorization", token(user)))
                    .andExpect("Outside food".equals(type) ? status().isCreated() : status().isBadRequest());
        }
        assertThat(posts.findByUserId(user.getId())).singleElement().satisfies(post -> {
            assertThat(post.getMealType()).isEqualTo("Outside food");
            assertThat(post.getCalories()).isEqualByComparingTo("350");
            assertThat(post.getPlannedMeal()).isNull();
        });
        assertThat(memberAccess.adminMemberToday(user.getId()).summary().completedMeals()).isZero();
    }

    @Test void adminProfileDetailsAreSavedAndMemberCannotChangeClubDetails() throws Exception {
        mvc.perform(patch("/api/profile").header("Authorization", admin()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Coach Arjun\",\"phone\":\"+919876543210\",\"clubName\":\"Mr Care\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Coach Arjun"))
                .andExpect(jsonPath("$.phone").value("+919876543210"))
                .andExpect(jsonPath("$.clubName").value("Mr Care"));
        mvc.perform(get("/api/profile").header("Authorization", admin())).andExpect(status().isOk())
                .andExpect(jsonPath("$.clubName").value("Mr Care"));
        var member = approve("member-profile@example.com");
        plan(member);
        mvc.perform(get("/api/plans/today").header("Authorization", token(member))).andExpect(status().isOk())
                .andExpect(jsonPath("$.consultant").value("Coach Arjun"));
        mvc.perform(patch("/api/profile").header("Authorization", token(member)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Updated Member\",\"dietaryPreferences\":\"Vegetarian\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Updated Member"));
        mvc.perform(patch("/api/profile").header("Authorization", token(member)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Updated Member\",\"clubName\":\"Not allowed\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/members").header("Authorization", admin())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("Updated Member"));
    }

    @Test void herbalifePostsEnforceExactCaloriesAndDashboardTotalsDespiteClientOverrides() throws Exception {
        var user = approve("herbalife@example.com");
        var names = List.of("🌿 Afresh morning", "SHAKE 🥤", "Hydrate 💧", "Beta💚heart", "Rebuild 💪", "Lift-off 🚀", "Afresh + Shake", "1 litre Z-Drink", "Unknown product 🍃", "Banana shake");
        var expected = List.of(4.0, 220.0, 14.0, 47.5, 174.75, 13.39, 224.0, 3.52, 0.0, 321.0);
        var expectedProtein = List.of(0.0, 29.0, 0.0, 0.0, 0.0, 0.0, 29.0, 4.95, 0.0, 99.0);
        var expectedCarbs = List.of(0.0, 17.0, 0.0, 0.0, 0.0, 0.0, 17.0, 0.0, 0.0, 99.0);
        var expectedFat = List.of(0.0, 4.36, 0.0, 0.0, 0.0, 0.0, 4.36, 0.0, 0.0, 99.0);
        var items = new ArrayList<SaveMealPlanRequest.Item>();
        for (int i = 0; i < names.size(); i++) items.add(new SaveMealPlanRequest.Item(
            i == names.size() - 1 ? "Snacks" : "Herbalife product", names.get(i), LocalTime.of(7 + i, 0), 999, 99, List.of(), null));
        plans.save(user.getId(), new SaveMealPlanRequest("Product plan", items));
        var scheduled = meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 5));
        for (int i = 0; i < scheduled.size(); i++) {
            var meal = scheduled.get(i);
            var metadata = new MockMultipartFile("metadata", "", "text/plain", json.writeValueAsBytes(Map.of(
                "plannedMealId", meal.getId(), "mealType", "Snacks", "mealName", i == 0 ? "Edited client name" : i == 8 ? "Shake" : meal.getName(),
                "calories", 321, "proteinGrams", 99, "carbsGrams", 99, "fatGrams", 99, "clientRequestId", "product-" + i)));
            mvc.perform(multipart("/api/meal-posts").file(metadata).file(new MockMultipartFile("image", "product.png", "image/png", png))
                    .header("Authorization", token(user))).andExpect(status().isCreated())
                    .andExpect(jsonPath("$.calories").value(expected.get(i)))
                    .andExpect(jsonPath("$.mealName").value(meal.getName()))
                    .andExpect(jsonPath("$.mealType").value(meal.getType()))
                    .andExpect(jsonPath("$.proteinGrams").value(expectedProtein.get(i)))
                    .andExpect(jsonPath("$.carbsGrams").value(expectedCarbs.get(i)))
                    .andExpect(jsonPath("$.fatGrams").value(expectedFat.get(i)));
            assertThat(posts.findByPlannedMealId(meal.getId()).orElseThrow().getCalories())
                    .isEqualByComparingTo(BigDecimal.valueOf(expected.get(i)));
        }
        mvc.perform(get("/api/dashboard").header("Authorization", token(user))).andExpect(status().isOk())
                .andExpect(jsonPath("$.calories").value(1022.16));
    }

    @Test void mealWaterAndTimerAppearInAdminJournalAndDashboard() throws Exception {
        var user = approve("journal@example.com"); plan(user);
        var meal = meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 5)).getFirst();
        var metadata = new MockMultipartFile("metadata", "", "text/plain", json.writeValueAsBytes(Map.of("plannedMealId", meal.getId(), "mealType", "Breakfast", "mealName", "Oats and fruit", "calories", 450, "proteinGrams", 25, "carbsGrams", 60, "fatGrams", 12, "clientRequestId", "test-post")));
        for (int i = 0; i < 2; i++) mvc.perform(multipart("/api/meal-posts").file(metadata).file(new MockMultipartFile("image", "meal.png", "image/png", png)).header("Authorization", token(user))).andExpect(status().isCreated());
        assertThat(posts.count()).isEqualTo(1);
        assertThat(notifications.findAll().stream().filter(n -> n.getKind() == PushDelivery.Kind.MEAL_POST).toList())
                .isEmpty();
        mvc.perform(post("/api/water").header("Authorization", token(user)).contentType(MediaType.APPLICATION_JSON).content("{\"amountMl\":250}")).andExpect(status().isCreated());
        mvc.perform(post("/api/activities").header("Authorization", token(user)).contentType(MediaType.APPLICATION_JSON).content("{\"activity\":\"Walk\",\"durationSeconds\":120}"))
                .andExpect(status().isCreated());
        mvc.perform(get("/api/admin/users/{id}/journal", user.getId()).header("Authorization", admin())).andExpect(status().isOk())
                .andExpect(jsonPath("$.today.summary.calories").value(450)).andExpect(jsonPath("$.today.summary.proteinGrams").value(25))
                .andExpect(jsonPath("$.today.summary.hydrationMl").value(250)).andExpect(jsonPath("$.today.activities[0].durationMinutes").value(2))
                .andExpect(jsonPath("$.today.meals[0].imageUrl").isNotEmpty());
        mvc.perform(get("/api/dashboard").header("Authorization", token(user))).andExpect(jsonPath("$.calories").value(450))
                .andExpect(jsonPath("$.completion", org.hamcrest.Matchers.allOf(org.hamcrest.Matchers.greaterThan(0), org.hamcrest.Matchers.lessThan(100))));
        mvc.perform(get("/api/admin/workspace").header("Authorization", admin())).andExpect(status().isOk()).andExpect(jsonPath("$.summary.mealLogsToday").value(1));
        plan(user);
        assertThat(posts.count()).isEqualTo(1);
    }

    @Test void adherenceChartUsesSavedMealsAcrossDaysAndStartsEmpty() throws Exception {
        var user = approve("charts@example.com");
        mvc.perform(get("/api/admin/workspace").header("Authorization", admin()))
                .andExpect(jsonPath("$.members[0].adherenceSeries").isEmpty());
        plan(user);
        var meal = meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 5)).getFirst();
        meal.setConsumed(true); meals.saveAndFlush(meal);
        setTime("2026-09-06T04:30:00Z");
        reminders.refresh();
        mvc.perform(get("/api/admin/workspace").header("Authorization", admin())).andExpect(status().isOk())
                .andExpect(jsonPath("$.members[0].adherenceSeries.length()").value(7))
                .andExpect(jsonPath("$.members[0].adherenceSeries[5].value").value(50))
                .andExpect(jsonPath("$.members[0].adherenceSeries[6].value").value(0))
                .andExpect(jsonPath("$.members[0].adherence").value(33))
                .andExpect(jsonPath("$.mealInsights.ranges['7D'].totalLogs").value(1))
                .andExpect(jsonPath("$.mealInsights.ranges['7D'].completionRate").value(50))
                .andExpect(jsonPath("$.mealInsights.ranges['7D'].series.length()").value(7))
                .andExpect(jsonPath("$.mealInsights.ranges['30D'].series.length()").value(30));
    }

    @Test void liveLeaderboardRanksEqualPercentagesByWhoReachedThemFirstAndDropsAfterDeletion() throws Exception {
        var timelyMember = approve("timely@example.com");
        var lateMember = approve("late@example.com");
        var day = LocalDate.of(2026, 9, 5);
        var timelyMeal = meals.saveAndFlush(Meal.builder().user(timelyMember).type("Breakfast").name("Oats")
                .mealDate(day).mealTime(LocalTime.of(8, 0)).calories(400).proteinGrams(20).consumed(true).build());
        var lateMeal = meals.saveAndFlush(Meal.builder().user(lateMember).type("Breakfast").name("Oats")
                .mealDate(day).mealTime(LocalTime.of(8, 0)).calories(400).proteinGrams(20).consumed(true).build());
        var timelyPost = posts.saveAndFlush(mealPost(timelyMember, timelyMeal, Instant.parse("2026-09-05T02:28:00Z"), "timely-post"));
        posts.saveAndFlush(mealPost(lateMember, lateMeal, Instant.parse("2026-09-05T02:27:00Z"), "late-post"));

        mvc.perform(get("/api/leaderboard").header("Authorization", token(timelyMember)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[0].memberId").value(lateMember.getId()))
                .andExpect(jsonPath("$.rows[0].viewer").value(false))
                .andExpect(jsonPath("$.rows[0].averageTimingMinutes").value(3))
                .andExpect(jsonPath("$.rows[1].memberId").value(timelyMember.getId()))
                .andExpect(jsonPath("$.rows[1].viewer").value(true))
                .andExpect(jsonPath("$.rows[1].averageTimingMinutes").value(2));

        mvc.perform(post("/api/water").header("Authorization", token(timelyMember)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"amountMl\":250}")).andExpect(status().isCreated());
        mvc.perform(post("/api/activities").header("Authorization", token(timelyMember)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"activity\":\"Walk\",\"durationSeconds\":1800,\"distanceKm\":2.0}"))
                .andExpect(status().isCreated());
        var fullRows = json.readTree(mvc.perform(get("/api/leaderboard").header("Authorization", token(timelyMember)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("rows");
        int fullScore = leaderboardScore(fullRows, timelyMember.getId());

        mvc.perform(delete("/api/activities").header("Authorization", token(timelyMember))).andExpect(status().isNoContent());
        var afterActivity = json.readTree(mvc.perform(get("/api/leaderboard").header("Authorization", admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("rows");
        int withoutActivity = leaderboardScore(afterActivity, timelyMember.getId());
        assertThat(withoutActivity).isLessThan(fullScore);

        mvc.perform(delete("/api/water").header("Authorization", token(timelyMember))).andExpect(status().isNoContent());
        var afterWater = json.readTree(mvc.perform(get("/api/leaderboard").header("Authorization", token(timelyMember)))
                .andReturn().getResponse().getContentAsString()).path("rows");
        int withoutWater = leaderboardScore(afterWater, timelyMember.getId());
        assertThat(withoutWater).isLessThan(withoutActivity);

        mvc.perform(delete("/api/meal-posts/{id}", timelyPost.getId()).header("Authorization", token(timelyMember)))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/leaderboard").header("Authorization", token(lateMember)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[0].memberId").value(lateMember.getId()))
                .andExpect(jsonPath("$.rows[1].memberId").value(timelyMember.getId()))
                .andExpect(jsonPath("$.rows[1].score").value(0));
    }

    @Test void leaderboardUpdatesImmediatelyAfterMealAndHabitCheckins() throws Exception {
        var member = approve("live-checkins@example.com");
        plans.save(member.getId(), new SaveMealPlanRequest("Daily", List.of(
                new SaveMealPlanRequest.Item("Breakfast", "Oats", LocalTime.of(8, 0), 400, 20, List.of(), null),
                new SaveMealPlanRequest.Item("Habit", "Stretch", LocalTime.of(9, 0), 0, 0, List.of(), null, "HEALTHY_HABIT", "Wellness"))));
        mvc.perform(get("/api/leaderboard").header("Authorization", admin()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.rows[0].score").value(0));
        var meal = meals.findByUserIdAndMealDateOrderByMealTime(member.getId(), LocalDate.of(2026, 9, 5)).getFirst();
        var metadata = new MockMultipartFile("metadata", "", "text/plain", json.writeValueAsBytes(Map.of(
                "plannedMealId", meal.getId(), "mealType", "Breakfast", "mealName", "Oats", "calories", 400,
                "proteinGrams", 20, "carbsGrams", 50, "fatGrams", 10, "clientRequestId", "leaderboard-checkin")));
        mvc.perform(multipart("/api/meal-posts").file(metadata).file(new MockMultipartFile("image", "meal.png", "image/png", png))
                .header("Authorization", token(member))).andExpect(status().isCreated());
        mvc.perform(get("/api/leaderboard").header("Authorization", admin()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows[0].mealsCompleted").value(1))
                .andExpect(jsonPath("$.rows[0].score").value(25));
        var habit = planItems.findByPlanIdOrderBySortOrder(planRepository.findFirstByUserIdAndActiveTrueOrderByStartDateDesc(member.getId()).orElseThrow().getId())
                .stream().filter(item -> item.getType() == PlanItem.Type.HEALTHY_HABIT).findFirst().orElseThrow();
        mvc.perform(post("/api/plans/items/{id}/complete", habit.getId()).header("Authorization", token(member)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/leaderboard").header("Authorization", admin()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows[0].tasksCompleted").value(1))
                .andExpect(jsonPath("$.rows[0].score").value(50));
    }

    @Test void leaderboardPhotosAreVersionedAuthenticatedAndLimitedToActiveMembers() throws Exception {
        var owner = approve("leader-photo@example.com");
        var viewer = approve("leader-viewer@example.com");
        mvc.perform(multipart("/api/profile/photo").file(new MockMultipartFile("image", "profile.png", "image/png", png))
                .with(request -> { request.setMethod("PUT"); return request; }).header("Authorization", token(owner)))
                .andExpect(status().isOk());
        var rows = json.readTree(mvc.perform(get("/api/leaderboard").header("Authorization", token(viewer)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("rows");
        var row = java.util.stream.StreamSupport.stream(rows.spliterator(), false)
                .filter(value -> value.path("memberId").asLong() == owner.getId()).findFirst().orElseThrow();
        String url = row.path("profileImageUrl").asText();
        assertThat(url).startsWith("/api/leaderboard/members/" + owner.getId() + "/photo?v=");
        mvc.perform(get(url).header("Authorization", token(viewer))).andExpect(status().isOk()).andExpect(content().contentType("image/jpeg"));
        mvc.perform(get(url).header("Authorization", admin())).andExpect(status().isOk());
        mvc.perform(get(url)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/users/{id}/profile-photo", owner.getId()).header("Authorization", token(viewer)))
                .andExpect(status().isForbidden());
        owner.setStatus(User.Status.PENDING); users.saveAndFlush(owner);
        mvc.perform(get(url).header("Authorization", token(viewer))).andExpect(status().isNotFound());
    }

    private int leaderboardScore(tools.jackson.databind.JsonNode rows, Long memberId) {
        return java.util.stream.StreamSupport.stream(rows.spliterator(), false)
                .filter(row -> row.path("memberId").asLong() == memberId).findFirst().orElseThrow().path("score").asInt();
    }

    private MealPost mealPost(User user, Meal meal, Instant postedAt, String requestId) {
        return MealPost.builder().user(user).plannedMeal(meal).mealType(meal.getType()).mealName(meal.getName())
                .calories(BigDecimal.valueOf(meal.getCalories())).proteinGrams(BigDecimal.valueOf(meal.getProteinGrams()))
                .carbsGrams(BigDecimal.ZERO).fatGrams(BigDecimal.ZERO).postedAt(postedAt)
                .mediaKey(requestId + ".png").mediaOriginalName("meal.png").mediaContentType("image/png")
                .mediaSize((long)png.length).clientRequestId(requestId).build();
    }

    @Test void attentionAndRemindersOnlyComeFromAssignedOverdueMeals() throws Exception {
        var user = approve("reminder@example.com"); reminders.refresh(); assertThat(reminders.attention()).isEmpty();
        plan(user); reminders.refresh(); reminders.refresh(); assertThat(reminders.attention()).hasSize(1);
        var meal = meals.findByUserIdAndMealDateOrderByMealTime(user.getId(), LocalDate.of(2026, 9, 5)).getFirst();
        meal.setConsumed(true); meals.saveAndFlush(meal); reminders.refresh(); assertThat(reminders.attention()).isEmpty();
    }
    @Test void scheduledMealDeadlineAppearsInAttentionWithoutImmediateAdminPush() throws Exception {
        var user = approve("deadline@example.com"); plan(user);
        setTime("2026-09-05T02:29:59Z");
        reminders.refresh(); assertThat(reminders.attention()).isEmpty();
        setTime("2026-09-05T02:30:00Z");
        reminders.refresh();
        mvc.perform(get("/api/admin/attention").header("Authorization", admin()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].memberId").value(user.getId()))
                .andExpect(jsonPath("$[0].category").value("Meals"));
        reminders.refresh();
        assertThat(notifications.findAll().stream().filter(event -> event.getUser().getRole() == User.Role.ADMIN
                && event.getKind() == PushDelivery.Kind.DEADLINE).toList())
                .isEmpty();
        assertThat(notifications.findAll().stream().filter(event -> event.getUser().getId().equals(user.getId())
                && event.getKind() == PushDelivery.Kind.DEADLINE).toList()).hasSize(1);
    }

    @Test void hydrationDeadlineUsesLocalDayGoalAndResolvesWhenGoalIsMet() throws Exception {
        var user = approve("hydration@example.com");
        user.setCreatedAt(Instant.parse("2026-09-05T00:00:00Z"));
        var profile = profiles.findByUserId(user.getId()).orElseThrow();
        profile.setWaterGoalMl(2500); profiles.save(profile);
        setTime("2026-09-05T14:30:00Z");
        reminders.refresh(); assertThat(reminders.attention()).isEmpty();
        setTime("2026-09-05T14:30:01Z");
        reminders.refresh(); reminders.refresh();
        assertThat(reminders.attention()).hasSize(1).allMatch(event -> event.get("category").equals("Hydration"));
        assertThat(notifications.findAll().stream().filter(event -> event.getUser().getRole() == User.Role.ADMIN
                && event.getKind() == PushDelivery.Kind.DEADLINE).toList()).isEmpty();
        water.save(WaterLog.builder().user(user).amountMl(2500).loggedAt(clock.instant()).build());
        reminders.refresh(); assertThat(reminders.attention()).isEmpty();
    }

    @Test void memberPresenceExpiresAndRequiresAnAuthenticatedHeartbeat() throws Exception {
        var user = approve("presence@example.com");
        mvc.perform(post("/api/presence")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/presence").header("Authorization", token(user))).andExpect(status().isNoContent());
        entityManager.flush(); entityManager.clear();
        mvc.perform(get("/api/admin/members").header("Authorization", admin()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].online").value(true))
                .andExpect(jsonPath("$[0].lastActiveAt").value("Active now"));
        setTime("2026-09-05T04:32:01Z");
        mvc.perform(get("/api/admin/members").header("Authorization", admin()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].online").value(false));
        mvc.perform(get("/api/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
    }

}
