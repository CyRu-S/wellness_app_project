package com.wellnessapp.service;

import com.wellnessapp.repository.MealPostRepository;
import com.wellnessapp.media.MediaProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;

@Service @RequiredArgsConstructor
public class MealPostRetentionService {
    private final MealPostRepository posts;
    private final MediaStorageService mediaStorage;
    private final Clock clock;
    private final MediaProperties settings;
    private final PlatformTransactionManager transactions;

    /** Historical method name retained for compatibility. Only image fields expire. */
    public int removeExpiredPosts() {
        if (!settings.isCleanupEnabled()) return 0;
        Instant cutoff=clock.instant().minus(Duration.ofDays(settings.getRetentionDays()));
        var transaction=new TransactionTemplate(transactions);
        int total=0, removed;
        do {
            removed=transaction.execute(status -> {
                var expired=posts.findTop100ByPostedAtLessThanEqualAndMediaKeyIsNotNullOrderByIdAsc(cutoff);
                var keys = new java.util.LinkedHashSet<String>();
                for (var post:expired) {
                    keys.add(post.getMediaKey());
                    if (post.getLegacyMediaKey()!=null) keys.add(post.getLegacyMediaKey());
                    if (post.getLegacyMediaKey()==null) post.setLegacyMediaKey(post.getMediaKey());
                    post.setMediaKey(null);post.setMediaOriginalName(null);post.setMediaContentType(null);post.setMediaSize(null);
                }
                posts.saveAllAndFlush(expired);
                keys.forEach(mediaStorage::queueExpired);
                return expired.size();
            });
            total+=removed;
        } while(removed==100);
        return total;
    }
}
