package com.wellnessapp.service;
import com.wellnessapp.entity.*;
import com.wellnessapp.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.List;
@Service @RequiredArgsConstructor public class NotificationService {
    private final UserRepository users; private final NotificationRepository notifications;
    private final Clock clock; private final ZoneId applicationZoneId;

    @Transactional(readOnly = true)
    public List<NotificationEvent> list(String email) {
        User user = users.findByEmailIgnoreCase(email).orElseThrow();
        if (user.getRole() != User.Role.ADMIN) return notifications.currentInbox(user.getId(), PushDelivery.Kind.NUDGE, todayStart(), org.springframework.data.domain.PageRequest.of(0, 30));
        Instant start = todayStart();
        return notifications.findByUserIdAndScheduledAtGreaterThanEqualAndScheduledAtLessThanOrderByScheduledAtDesc(
                user.getId(), start, start.plus(Duration.ofDays(1)));
    }

    @Transactional
    public int removeExpiredAdminNotifications() {
        return notifications.deleteByUserRoleAndScheduledAtBefore(User.Role.ADMIN, todayStart());
    }

    @Transactional
    public void markRead(String email, Long id) {
        var user = users.findByEmailIgnoreCase(email).orElseThrow();
        var event = notifications.findById(id).filter(n -> n.getUser().getId().equals(user.getId()))
                .orElseThrow(() -> new com.wellnessapp.exception.NotFoundException("Notification not found"));
        event.setRead(true);
    }

    @Transactional
    public void markRead(String email, List<Long> ids) {
        var user = users.findByEmailIgnoreCase(email).orElseThrow();
        var uniqueIds = new java.util.HashSet<>(ids);
        if (notifications.markReadByUserIdAndIdIn(user.getId(), uniqueIds) != uniqueIds.size())
            throw new com.wellnessapp.exception.NotFoundException("Notification not found");
    }

    @Transactional
    public long clear(String email) {
        return notifications.deleteByUserId(users.findByEmailIgnoreCase(email).orElseThrow().getId());
    }

    private Instant todayStart() {
        return LocalDate.now(clock.withZone(applicationZoneId)).atStartOfDay(applicationZoneId).toInstant();
    }
}

