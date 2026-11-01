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
        var hundred = IntStream.range(0, 100).mapToObj(index -> MealPost.builder().mediaKey("old-" + index).build()).toList();
        var five = hundred.subList(0, 5);
        when(posts.findTop100ByPostedAtLessThanOrderByIdAsc(any())).thenReturn(hundred, hundred, five);
        var service = new MealPostRetentionService(posts, storage, Clock.systemUTC(), ZoneId.of("Asia/Kolkata"), transactions);
        assertThat(service.removeExpiredPosts()).isEqualTo(205);
        verify(posts, times(3)).findTop100ByPostedAtLessThanOrderByIdAsc(any());
        verify(posts, times(3)).flush();
        verify(storage, times(205)).deleteQuietly(any());
        verify(transactions, times(3)).commit(any());
        verify(transactions, never()).rollback(any());
    }
}
