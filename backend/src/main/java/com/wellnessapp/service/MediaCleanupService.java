package com.wellnessapp.service;

import com.wellnessapp.media.MediaProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;

@Service @RequiredArgsConstructor
public class MediaCleanupService {
    private final JdbcTemplate database;
    private final MediaStorageService storage;
    private final MediaProperties settings;
    private final Clock clock;
    private final PlatformTransactionManager transactions;
    private record Task(UUID id, UUID token, UUID assetId, String backend,String key,int attempts) {}

    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public int runOnce() {
        if(!settings.isCleanupEnabled()) return 0;
        reconcilePending();
        int done=0;
        for(int i=0;i<settings.getCleanupBatchSize();i++) {
            Task task=new TransactionTemplate(transactions).execute(status -> claim());
            if(task==null) break;
            boolean success;
            try { storage.deleteObject(task.backend(),task.key());success=true; }
            catch(RuntimeException error) { success=false; }
            boolean deleted=success;
            int changed=new TransactionTemplate(transactions).execute(status -> finish(task,deleted));
            if(success && changed==1) done++;
        }
        return done;
    }
    private Task claim() {
        var now=Timestamp.from(clock.instant());
        String legacy=settings.isLegacyPurgeEnabled()?"":" AND NOT (backend='LEGACY_DB' AND reason='MIGRATION_LEGACY')";
        var tasks=database.query("SELECT id,asset_id,backend,object_key,attempts FROM media_deletion_tasks WHERE ((status='PENDING' AND next_attempt_at<=?) OR (status='CLAIMED' AND lease_until<=?))"+legacy+" ORDER BY next_attempt_at,id LIMIT 1 FOR UPDATE SKIP LOCKED",
                (rs,row) -> new Task(rs.getObject(1,UUID.class),UUID.randomUUID(),rs.getObject(2,UUID.class),rs.getString(3),rs.getString(4),rs.getInt(5)),now,now);
        if(tasks.isEmpty()) return null;
        var task=tasks.getFirst();
        database.update("UPDATE media_deletion_tasks SET status='CLAIMED',claim_token=?,lease_until=?,attempts=attempts+1 WHERE id=?",task.token(),Timestamp.from(clock.instant().plusSeconds(settings.getDeletionLeaseSeconds())),task.id());
        return task;
    }
    private int finish(Task task,boolean success) {
        int changed;
        if(success) changed=database.update("UPDATE media_deletion_tasks SET status='DONE',completed_at=?,lease_until=NULL,safe_error=NULL WHERE id=? AND status='CLAIMED' AND claim_token=?",Timestamp.from(clock.instant()),task.id(),task.token());
        else changed=database.update("UPDATE media_deletion_tasks SET status='PENDING',next_attempt_at=?,lease_until=NULL,safe_error='DELETE_RETRY' WHERE id=? AND status='CLAIMED' AND claim_token=?",Timestamp.from(clock.instant().plusSeconds(Math.min(3600,15L*(1L<<Math.min(task.attempts(),8))))),task.id(),task.token());
        if(changed==1 && success && task.assetId()!=null) database.update("UPDATE media_assets SET state='DELETED',updated_at=? WHERE id=? AND state='DELETING' AND NOT EXISTS (SELECT 1 FROM media_deletion_tasks WHERE asset_id=? AND status<>'DONE')",Timestamp.from(clock.instant()),task.assetId(),task.assetId());
        return changed;
    }
    public int reconcilePending() {
        if(!settings.isCleanupEnabled()) return 0;
        return new TransactionTemplate(transactions).execute(status -> {
            var cutoff=Timestamp.from(clock.instant().minus(Duration.ofMinutes(settings.getPendingUploadTtlMinutes())));
            var keys=database.query("SELECT object_key FROM media_assets WHERE state IN ('PENDING','FAILED') AND created_at<=? ORDER BY created_at LIMIT ? FOR UPDATE SKIP LOCKED",(rs,row) -> rs.getString(1),cutoff,settings.getCleanupBatchSize());
            int queued=0;
            for(String key:keys) if(!storage.hasReferences(key)) { storage.queueDeletion(key,"ABANDONED");queued++; }
            return queued;
        });
    }
}
