package com.wellnessapp.repository;
import com.wellnessapp.entity.Meal;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDate;
import java.util.List;
public interface MealRepository extends JpaRepository<Meal, Long> {
    interface Summary {
        Long getMemberId();
        LocalDate getMealDate();
        java.time.LocalTime getMealTime();
        String getType();
        boolean isConsumed();
    }
    @org.springframework.data.jpa.repository.Query("select m.user.id as memberId, m.mealDate as mealDate, m.mealTime as mealTime, m.type as type, m.consumed as consumed from Meal m where m.mealDate between :start and :end")
    List<Summary> summaryBetween(LocalDate start, LocalDate end);
    @org.springframework.data.jpa.repository.Query("select meal.id from Meal meal where meal.id in :ids and meal.consumed = false")
    List<Long> incompleteIds(java.util.Collection<Long> ids);
    interface Streak {
        Long getMemberId();
        int getLength();
    }

    // Walk backwards only through the current streak. The index also serves each date existence check.
    @org.springframework.data.jpa.repository.Query(value = """
            with recursive streak(user_id, meal_date, length) as (
                select u.id,
                    case when exists (select 1 from meals m where m.user_id = u.id and m.consumed = true
                                      and m.meal_date = :today)
                         then cast(:today as date) else cast(:yesterday as date) end, 1
                from users u
                where u.id in (:userIds) and exists (
                    select 1 from meals m where m.user_id = u.id and m.consumed = true
                    and m.meal_date between :yesterday and :today
                )
                union all
                select s.user_id, cast(cast(s.meal_date as date) - interval '1' day as date), s.length + 1
                from streak s
                where exists (
                    select 1 from meals m where m.user_id = s.user_id and m.consumed = true
                    and m.meal_date = cast(cast(s.meal_date as date) - interval '1' day as date)
                )
            )
            select user_id as "memberId", max(length) as "length" from streak group by user_id order by user_id
            """, nativeQuery = true)
    List<Streak> currentStreaks(java.util.Collection<Long> userIds, LocalDate today, LocalDate yesterday);
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"user", "planItem", "planItem.plan", "planItem.plan.user"})
    List<Meal> findByMealDateOrderByMealTime(LocalDate mealDate);
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"user", "planItem"})
    List<Meal> findByUserIdInAndMealDateOrderByMealTime(java.util.Collection<Long> userIds, LocalDate mealDate);
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"user", "planItem", "planItem.plan", "planItem.plan.user"})
    List<Meal> findByMealDateBetween(LocalDate start, LocalDate end);
    List<Meal> findByUserIdAndMealDateOrderByMealTime(Long userId, LocalDate mealDate);
    List<Meal> findByPlanItemIdIn(java.util.Collection<Long> planItemIds);
    java.util.Optional<Meal> findByIdAndUserId(Long id, Long userId);
}

