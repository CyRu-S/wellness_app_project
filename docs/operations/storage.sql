-- Supabase operator check after V29 only. Reads metadata, never edits Storage.
WITH links AS (
    SELECT media_key AS key, media_asset_id AS asset, user_id, 'MEAL' AS purpose
    FROM public.meal_posts WHERE media_key IS NOT NULL
    UNION ALL
    SELECT photo_media_key, photo_asset_id, user_id, 'PROFILE'
    FROM public.user_profiles WHERE photo_media_key IS NOT NULL
), expected AS (
    SELECT k.key, k.bytes FROM public.media_assets a
    CROSS JOIN LATERAL (VALUES (a.object_key,a.byte_size),(a.thumbnail_key,a.thumbnail_size)) k(key,bytes)
    WHERE a.backend='S3' AND a.state='READY' AND k.key IS NOT NULL
), actual AS (
    SELECT name, (metadata->>'size')::bigint AS bytes FROM storage.objects WHERE bucket_id='media'
)
SELECT (SELECT NOT public FROM storage.buckets WHERE id='media') AS private_bucket,
       (SELECT count(*) FROM actual) AS bucket_objects,
       (SELECT coalesce(sum(bytes),0) FROM actual) AS bucket_bytes,
       (SELECT count(*) FROM expected e LEFT JOIN actual a ON a.name=e.key
        WHERE a.name IS NULL OR a.bytes IS DISTINCT FROM e.bytes) AS missing_or_wrong_size,
       (SELECT count(*) FROM actual a LEFT JOIN expected e ON e.key=a.name
        WHERE e.key IS NULL) AS outside_ready_inventory,
       (SELECT count(*) FROM links l LEFT JOIN public.media_assets a ON a.id=l.asset
        LEFT JOIN public.media_objects m ON m.media_key=l.key
        WHERE (l.asset IS NULL AND m.media_key IS NULL)
           OR (l.asset IS NOT NULL AND (a.id IS NULL OR a.state <> 'READY'
               OR a.object_key <> l.key OR a.owner_user_id IS DISTINCT FROM l.user_id
               OR a.purpose IS DISTINCT FROM l.purpose OR a.backend='FILESYSTEM'
               OR (a.backend='LEGACY_DB' AND m.media_key IS NULL)))) AS broken_links,
       (SELECT count(*) FROM public.media_deletion_tasks WHERE status <> 'DONE') AS backlog,
       (SELECT count(*) FROM public.media_deletion_tasks WHERE status='CLAIMED' AND lease_until < now()) AS overdue_leases;
