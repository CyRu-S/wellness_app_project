package com.wellnessapp.repository;
import com.wellnessapp.entity.MissedEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
public interface MissedEventRepository extends JpaRepository<MissedEvent, Long> {
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = "user")
    List<MissedEvent> findByResolvedFalseOrderByMissedAtDesc();
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = "user")
    List<MissedEvent> findByUserIdAndResolvedFalseOrderByMissedAtDesc(Long userId);
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = "user")
    List<MissedEvent> findByResolvedFalseAndMissedAtGreaterThanEqualAndMissedAtLessThanOrderByMissedAtDesc(java.time.Instant start, java.time.Instant end);
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = "user")
    List<MissedEvent> findByUserIdAndResolvedFalseAndMissedAtGreaterThanEqualAndMissedAtLessThanOrderByMissedAtDesc(Long userId, java.time.Instant start, java.time.Instant end);
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update MissedEvent e set e.resolved = true where e.resolved = false and e.missedAt < :start")
    int resolveBefore(@org.springframework.data.repository.query.Param("start") java.time.Instant start);
    long countByResolvedFalse();
    java.util.Optional<MissedEvent> findBySourceKey(String sourceKey);
}

