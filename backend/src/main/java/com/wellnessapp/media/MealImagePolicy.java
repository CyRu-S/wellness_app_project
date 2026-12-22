package com.wellnessapp.media;

import com.wellnessapp.entity.MealPost;
import org.springframework.stereotype.Component;
import lombok.RequiredArgsConstructor;
import java.time.*;

@Component @RequiredArgsConstructor
public class MealImagePolicy {
    private final MediaProperties settings;
    private final Clock clock;
    public Instant expiresAt(MealPost post) { return post.getPostedAt().plus(Duration.ofDays(settings.getRetentionDays())); }
    public boolean available(MealPost post) { return post.getMediaKey()!=null && clock.instant().isBefore(expiresAt(post)); }
    public String imageUrl(MealPost post) {
        if (!available(post)) return null;
        return "/api/meal-posts/"+post.getId()+"/image?expires="+expiresAt(post).toEpochMilli()+"&v="+post.getMediaKey();
    }
}
