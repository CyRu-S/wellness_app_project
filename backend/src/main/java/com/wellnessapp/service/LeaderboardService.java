package com.wellnessapp.service;

import com.wellnessapp.dto.leaderboard.LeaderboardResponse;
import com.wellnessapp.exception.NotFoundException;
import com.wellnessapp.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.*;

@Service @RequiredArgsConstructor
public class LeaderboardService {
    private final UserRepository users;
    private final LeaderboardSnapshotService snapshots;
    private final Clock clock;
    private final ZoneId applicationZoneId;

    public LeaderboardResponse get(String viewerEmail) {
        var viewer = users.findByEmailIgnoreCase(viewerEmail).orElseThrow(() -> new NotFoundException("Account not found"));
        var day = LocalDate.now(clock.withZone(applicationZoneId));
        return new LeaderboardResponse(day, clock.instant(), viewer.getId(), rows(viewer.getId()));
    }

    public List<LeaderboardResponse.Row> rows(Long viewerId) {
        return snapshots.snapshot(LocalDate.now(clock.withZone(applicationZoneId))).stream().map(row ->
                new LeaderboardResponse.Row(row.memberId(), row.name(), row.initials(), row.profileImageUrl(), row.rank(),
                        row.score(), row.adherenceScore(), row.timingScore(), row.mealsCompleted(), row.mealsPlanned(),
                        row.postedMeals(), row.onTimePosts(), row.averageTimingMinutes(), row.tasksCompleted(), row.tasksPlanned(),
                        row.hydrationMl(), row.hydrationGoalMl(), row.activityMinutes(), row.percentageReachedAt(),
                        Objects.equals(viewerId, row.memberId()))).toList();
    }
}
