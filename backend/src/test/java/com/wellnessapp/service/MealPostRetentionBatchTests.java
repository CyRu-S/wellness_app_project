package com.wellnessapp.service;

import com.wellnessapp.entity.MealPost;
import com.wellnessapp.repository.MealPostRepository;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import java.time.*;
import java.util.stream.IntStream;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MealPostRetentionBatchTests {
    @Test void cleanupCommitsAndReleasesEachHundredPostsBeforeFetchingTheNextBatch() {
        var posts = mock(MealPostRepository.class);
        var storage = mock(MediaStorageService.class);
        var transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        var all = IntStream.range(0, 205).mapToObj(index -> MealPost.builder().mediaKey("old-" + index).build()).toList();
        all.getFirst().setLegacyMediaKey("pre-migration.jpg");
        when(posts.findTop100ByPostedAtLessThanEqualAndMediaKeyIsNotNullOrderByIdAsc(any())).thenReturn(all.subList(0,100),all.subList(100,200),all.subList(200,205));
        var service = new MealPostRetentionService(posts, storage, Clock.systemUTC(), new com.wellnessapp.media.MediaProperties(), transactions);
        assertThat(service.removeExpiredPosts()).isEqualTo(205);
        verify(posts, times(3)).findTop100ByPostedAtLessThanEqualAndMediaKeyIsNotNullOrderByIdAsc(any());
        verify(posts, times(3)).saveAllAndFlush(any());
        verify(posts, never()).deleteAll(any());
        verify(storage, times(206)).queueExpired(any());
        verify(storage).queueExpired("pre-migration.jpg");
        assertThat(all).allMatch(post -> post.getMediaKey()==null && post.getLegacyMediaKey()!=null);
        verify(transactions, times(3)).commit(any());
        verify(transactions, never()).rollback(any());
    }
}
