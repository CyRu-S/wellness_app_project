package com.wellnessapp.service;

import com.wellnessapp.entity.MealPost;
import com.wellnessapp.repository.MealPostRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.*;

@Service
@RequiredArgsConstructor
public class MealPostRetentionService {
    private final MealPostRepository posts;
    private final MediaStorageService mediaStorage;
    private final Clock clock;
    private final ZoneId applicationZoneId;
    private final org.springframework.transaction.PlatformTransactionManager transactions;

    public int removeExpiredPosts() {
        LocalDate today = LocalDate.now(clock.withZone(applicationZoneId));
        Instant cutoff = today.minusDays(AdminMemberJournalService.RETENTION_DAYS)
                .atStartOfDay(applicationZoneId).toInstant();
        var transaction = new org.springframework.transaction.support.TransactionTemplate(transactions);
        int total = 0;
        int removed;
        do {
            // Each commit releases the persistence context and connection before
            // the next batch, including after a long deployment outage.
            removed = transaction.execute(status -> {
                var expired = posts.findTop100ByPostedAtLessThanOrderByIdAsc(cutoff);
                posts.deleteAll(expired);
                posts.flush();
                expired.forEach(post -> mediaStorage.deleteQuietly(post.getMediaKey()));
                return expired.size();
            });
            total += removed;
        } while (removed == 100);
        return total;
    }
}
