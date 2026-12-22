-- Run as an authorized database operator. V24 and later, no row data or photo payloads returned.
WITH refs AS (
    SELECT media_key, posted_at <= now() - interval '168 hours' AS expired
    FROM public.meal_posts WHERE media_key IS NOT NULL
    UNION ALL
    SELECT photo_media_key, false FROM public.user_profiles WHERE photo_media_key IS NOT NULL
), grouped AS (
    SELECT media_key, bool_and(expired) AS expired_only FROM refs GROUP BY media_key
), objects AS (
    SELECT m.media_key, octet_length(m.content) AS bytes, g.expired_only
    FROM public.media_objects m LEFT JOIN grouped g USING (media_key)
)
SELECT now() AS measured_at,
       current_setting('server_version_num')::int / 10000 AS pg_major,
       (SELECT version FROM public.flyway_schema_history WHERE success AND version IS NOT NULL
        ORDER BY installed_rank DESC LIMIT 1) AS flyway,
       (SELECT count(*) FROM public.flyway_schema_history WHERE NOT success) AS failed_migrations,
       pg_database_size(current_database()) AS database_bytes,
       pg_total_relation_size('public.media_objects') AS media_relation_bytes,
       (SELECT count(*) FROM public.users) AS accounts,
       (SELECT count(*) FROM public.user_profiles WHERE photo_media_key IS NOT NULL) AS profiles_with_photos,
       (SELECT count(*) FROM public.meal_posts) AS meals,
       (SELECT count(*) FROM public.meal_posts WHERE posted_at > now()) AS future_posts,
       (SELECT count(*) FROM public.meal_posts WHERE media_key IS NOT NULL
          AND posted_at <= now() - interval '168 hours') AS overdue_links,
       (SELECT sum(calories) FROM public.meal_posts) AS calories,
       (SELECT sum(protein_grams) FROM public.meal_posts) AS protein,
       (SELECT sum(carbs_grams) FROM public.meal_posts) AS carbs,
       (SELECT sum(fat_grams) FROM public.meal_posts) AS fat,
       count(*) AS db_objects,
       count(*) FILTER (WHERE expired_only) AS expired_only_objects,
       coalesce(sum(bytes) FILTER (WHERE expired_only), 0) AS expired_only_bytes,
       coalesce(sum(bytes) FILTER (WHERE NOT expired_only), 0) AS active_bytes,
       count(*) FILTER (WHERE expired_only IS NULL) AS unlinked_db_objects
FROM objects;
