package com.wellnessapp.repository;
import com.wellnessapp.entity.NotificationEvent;
import com.wellnessapp.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
public interface NotificationRepository extends JpaRepository<NotificationEvent, Long> {
    List<NotificationEvent> findTop30ByUserIdOrderByScheduledAtDesc(Long userId);
    @Query("select event from NotificationEvent event where event.user.id = :userId and (event.kind is null or event.kind <> :kind or event.scheduledAt >= :start) order by event.scheduledAt desc")
    List<NotificationEvent> currentInbox(@Param("userId") Long userId, @Param("kind") com.wellnessapp.entity.PushDelivery.Kind kind,
            @Param("start") Instant start, org.springframework.data.domain.Pageable page);

    long deleteByUserId(Long userId);
    List<NotificationEvent> findByUserIdAndScheduledAtGreaterThanEqualAndScheduledAtLessThanOrderByScheduledAtDesc(Long userId, Instant start, Instant end);
    @Modifying(flushAutomatically = true, clearAutomatically = true) @Query("delete from NotificationEvent event where event.user.role = :role and event.scheduledAt < :cutoff")
    int deleteByUserRoleAndScheduledAtBefore(@Param("role") User.Role role, @Param("cutoff") Instant cutoff);
    boolean existsBySourceKey(String sourceKey);
    boolean existsBySourceKeyStartingWith(String sourceKeyPrefix);
    @Query("select event.sourceKey from NotificationEvent event where event.sourceKey like concat(:prefix, '%')")
    List<String> sourceKeysStartingWith(@Param("prefix") String prefix);
    @Query("select event.sourceKey from NotificationEvent event where event.sourceKey like concat(:prefix, '%') and event.scheduledAt >= :cutoff")
    List<String> sourceKeysStartingWithSince(@Param("prefix") String prefix, @Param("cutoff") Instant cutoff);
    Optional<NotificationEvent> findFirstByUserIdAndSourceKeyStartingWithAndScheduledAtGreaterThanEqualOrderByScheduledAtDesc(
            Long userId, String sourceKeyPrefix, Instant cutoff);
    @Query("select distinct event.user.id from NotificationEvent event where event.kind = :kind and event.scheduledAt >= :start and event.scheduledAt < :end")
    List<Long> userIdsByKindBetween(@Param("kind") com.wellnessapp.entity.PushDelivery.Kind kind, @Param("start") Instant start, @Param("end") Instant end);
    @Query("select distinct event.user.id from NotificationEvent event where event.user.id in :userIds and event.kind = :kind and event.scheduledAt >= :start and event.scheduledAt < :end")
    List<Long> userIdsByKindAndUserIdInBetween(@Param("kind") com.wellnessapp.entity.PushDelivery.Kind kind,
            @Param("userIds") java.util.Collection<Long> userIds, @Param("start") Instant start, @Param("end") Instant end);
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update NotificationEvent event set event.read = true where event.user.id = :userId and event.id in :ids")
    int markReadByUserIdAndIdIn(@Param("userId") Long userId, @Param("ids") java.util.Collection<Long> ids);
    @Query("select event.sourceKey from NotificationEvent event where event.sourceKey in :keys")
    List<String> existingSourceKeys(@Param("keys") java.util.Collection<String> keys);
}

