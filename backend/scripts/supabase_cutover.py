"""Attach already verified V24 copies on the SAME Supabase project after Flyway V29.

Dry run by default. Use media_migration.py transfer before switching the app.
Pause writers and cleanup, verify a fresh backup and configure the new API for S3
before executing. This tool never removes database bytes or bucket objects.
"""
import argparse
import hashlib
import json
from pathlib import Path
import sqlite3
import sys
import uuid
from datetime import datetime, timedelta

import media_migration as media


def require(ok, message):
    if not ok:
        raise ValueError(message)


def checked(row, source_id):
    purpose = row["purpose"]
    require(purpose in ("MEAL", "PROFILE"), "Unexpected purpose")
    name = f"{source_id}:{purpose}:{row['row_id']}:{row['legacy_key']}"
    identifier = uuid.uuid5(media.NAMESPACE, name)
    suffix = {"image/jpeg": "jpg", "image/png": "png", "image/webp": "webp"}[row["content_type"]]
    require(row["association"] == name and row["object_key"] == f"{identifier}.{suffix}",
            "Object does not belong to this association")
    created = datetime.fromisoformat(row["original_created_at"])
    expiry = created + timedelta(days=7) if purpose == "MEAL" else None
    require((datetime.fromisoformat(row["expires_at"]) if row["expires_at"] else None) == expiry,
            "Retention policy mismatch")
    require(0 < row["byte_size"] <= media.MAX_BYTES, "Invalid object size")
    return identifier, created, expiry


def inventory(db, rows, source_id):
    """Compare a V24 snapshot with verified copies without exporting image bodies."""
    with media.read_transaction(db):
        db.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ")
        eligible = db.execute("""
            WITH photos AS (
                SELECT 'MEAL' AS purpose, id,user_id,media_key,media_content_type,posted_at
                FROM public.meal_posts
                WHERE media_key IS NOT NULL AND posted_at > now()-interval '168 hours'
                  AND posted_at <= now()
                UNION ALL
                SELECT 'PROFILE',p.id,p.user_id,p.photo_media_key,p.photo_content_type,u.created_at
                FROM public.user_profiles p JOIN public.users u ON u.id=p.user_id
                WHERE p.photo_media_key IS NOT NULL
            )
            SELECT p.*,octet_length(o.content),encode(sha256(o.content),'hex')
            FROM photos p LEFT JOIN public.media_objects o ON o.media_key=p.media_key
        """).fetchall()
        objects = {key: (size, mime) for key, size, mime in db.execute("""
            SELECT name,(metadata->>'size')::bigint,metadata->>'mimetype'
            FROM storage.objects WHERE bucket_id='media'
        """)}
    copies = {(r["purpose"], r["row_id"], r["legacy_key"]): r for r in rows}
    verified = dict(MEAL=0, PROFILE=0)
    matched, total = set(), 0
    for purpose, key_id, owner, old, mime, created, size, digest in eligible:
        r = copies.get((purpose, key_id, old))
        if not r or r["state"] != "VERIFIED":
            continue
        _, timestamp, _ = checked(r, source_id)
        if (r["owner_id"], r["content_type"], timestamp, r["byte_size"], r["sha256"]) != (
                owner, mime, created, size, digest):
            continue
        if objects.get(r["object_key"]) != (size, mime):
            continue
        matched.add(r["object_key"])
        verified[purpose] += 1
        total += size
    return dict(eligible=len(eligible), verified=verified, bytes=total,
                unmatched=len(eligible)-len(matched), bucketObjects=len(objects),
                outsideCurrentSelection=len(objects.keys()-matched))


def reconcile(db, rows, source_id, execute):
    """All links commit together. No network storage requests while holding locks."""
    counts = dict(linkable=0, linked=0, alreadyLinked=0, stale=0, expired=0)
    with db.transaction():
        db.execute("SET LOCAL lock_timeout='2s'")
        db.execute("SET LOCAL statement_timeout='20s'")
        if execute:
            db.execute("LOCK TABLE public.meal_posts, public.user_profiles, public.media_objects, "
                       "public.media_assets IN SHARE ROW EXCLUSIVE MODE")
        # Compare full payload hashes on the server without exporting photo bytes.
        now = db.execute("SELECT clock_timestamp()").fetchone()[0]
        for purpose, table, key, asset, legacy, mime, size, created in [
            ("MEAL", "meal_posts", "media_key", "media_asset_id", "legacy_media_key",
             "media_content_type", "media_size", "p.posted_at"),
            ("PROFILE", "user_profiles", "photo_media_key", "photo_asset_id", "legacy_photo_media_key",
             "photo_content_type", "photo_size", "u.created_at"),
        ]:
            subset = [r for r in rows if r["purpose"] == purpose]
            ids = [r["row_id"] for r in subset]
            # All SQL identifiers above are fixed, never taken from the manifest.
            current = db.execute(f"""
                SELECT p.id,p.user_id,p.{key},p.{asset},p.{legacy},p.{mime},{created},
                       octet_length(o.content),encode(sha256(o.content),'hex')
                FROM public.{table} p JOIN public.users u ON u.id=p.user_id
                LEFT JOIN public.media_objects o ON o.media_key=p.{key}
                WHERE p.id=ANY(%s)""", (ids,)).fetchall()
            by_id = {r[0]: r[1:] for r in current}
            inserts, updates = [], []
            for row in subset:
                identifier, original, expires = checked(row, source_id)
                if expires and expires <= now:
                    counts["expired"] += 1
                    continue
                record = by_id.get(row["row_id"])
                if not record or record[0] != row["owner_id"] or record[1] not in (
                        row["object_key"], row["legacy_key"]):
                    counts["stale"] += 1
                    continue
                owner, active, asset_id, old, content_type, timestamp, length, digest = record
                require(timestamp == original and content_type == row["content_type"], "Metadata changed")
                if active == row["object_key"]:
                    require(asset_id == identifier and old == row["legacy_key"], "Conflicting link")
                    counts["alreadyLinked"] += 1
                    continue
                require(asset_id is None and old is None, "Unexpected existing asset")
                require((length, digest) == (row["byte_size"], row["sha256"]), "Source bytes changed")
                inserts.append((identifier, owner, purpose, row["object_key"], content_type,
                                length, digest, original, expires, active))
                updates.append((row["object_key"], identifier, length, row["row_id"], owner, active))
            counts["linkable"] += len(updates)
            if execute and updates:
                with db.cursor() as cur:
                    cur.executemany("""INSERT INTO public.media_assets
                        (id, owner_user_id, purpose, backend, state, object_key, content_type,
                         byte_size, sha256, original_created_at, expires_at, legacy_key, created_at, updated_at)
                        VALUES (%s,%s,%s,'S3','READY',%s,%s,%s,%s,%s,%s,%s,now(),now())""", inserts)
                    cur.executemany(f"""UPDATE public.{table}
                        SET {legacy}={key}, {key}=%s, {asset}=%s, {size}=%s
                        WHERE id=%s AND user_id=%s AND {key}=%s AND {asset} IS NULL""", updates)
                    require(cur.rowcount == len(updates), "Concurrent write")
                    counts["linked"] += cur.rowcount
        if execute:
            require(db.execute("""SELECT count(*) FROM (
                SELECT id FROM public.meal_posts WHERE media_key IS NOT NULL
                AND media_asset_id IS NULL AND posted_at > clock_timestamp()-interval '168 hours'
                UNION ALL SELECT id FROM public.user_profiles WHERE photo_media_key IS NOT NULL
                AND photo_asset_id IS NULL) AS remaining""").fetchone()[0] == 0, "Incomplete final transfer")
    return counts


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-properties", type=Path, required=True)
    parser.add_argument("--s3-env", type=Path, required=True)
    parser.add_argument("--manifest", type=Path, required=True)
    parser.add_argument("--project-ref", required=True)
    parser.add_argument("--inventory", action="store_true",
                        help="Read-only V24 coverage check against the transfer ledger and Storage metadata")
    parser.add_argument("--execute", action="store_true")
    parser.add_argument("--writers-frozen", action="store_true")
    parser.add_argument("--backup-verified", action="store_true")
    parser.add_argument("--api-s3-ready", action="store_true")
    args = parser.parse_args()
    require(not (args.inventory and args.execute), "Inventory is read-only")
    require(not args.execute or (args.writers_frozen and args.backup_verified and args.api_s3_ready),
            "Missing release confirmations")
    args.source_service = None
    endpoint = f"https://{args.project_ref}.storage.supabase.co/storage/v1/s3"
    cfg = media.env_file(args.s3_env)
    require(cfg.get("S3_ENDPOINT") == endpoint and cfg.get("S3_BUCKET") == "media" and
            cfg.get("S3_PATH_STYLE", "").lower() == "true", "Unexpected S3 configuration")
    ledger = sqlite3.connect(args.manifest.resolve().as_uri()+"?mode=ro", uri=True)
    ledger.row_factory = sqlite3.Row
    settings = dict(ledger.execute("SELECT name,value FROM settings"))
    require(settings.get("retention_days") == "7" and settings.get("format") == "1" and
            settings.get("target") == hashlib.sha256(f"{endpoint}/media".encode()).hexdigest(),
            "Unexpected manifest")
    rows = ledger.execute("SELECT * FROM images").fetchall()
    ledger.close()
    require(rows and (args.inventory or all(r["state"] in ("VERIFIED", "EXPIRED") for r in rows)),
            "Incomplete manifest")
    with media.source_connect(args) as db:
        require((db.info.host.endswith(".pooler.supabase.com") and
                 db.info.user.endswith("." + args.project_ref)) or
                db.info.host == f"db.{args.project_ref}.supabase.co", "Unexpected database")
        source_id, _ = media.identity(db)
        require(source_id == settings["source"], "Different source")
        with media.read_transaction(db):
            server = db.execute("SELECT oid::text,inet_server_addr()::text,inet_server_port() "
                                "FROM pg_database WHERE datname=current_database()").fetchone()
            require(hashlib.sha256(json.dumps(server).encode()).hexdigest() == settings["source_server"],
                    "Source server changed")
            require(db.execute("SELECT public FROM storage.buckets WHERE id='media'").fetchone() == (False,),
                    "Private bucket required")
            version = db.execute("SELECT version FROM public.flyway_schema_history WHERE version IS NOT NULL "
                                 "AND success ORDER BY installed_rank DESC LIMIT 1").fetchone()[0]
            require(version == ("24" if args.inventory else "29"), "Unexpected schema version")
            now = db.execute("SELECT now()").fetchone()[0]
        if args.inventory:
            report = inventory(db, rows, source_id)
            print(json.dumps(report))
            if report["unmatched"] or report["outsideCurrentSelection"]:
                sys.exit(2)
            return
        client, bucket = media.s3_client(args.s3_env)
        try:
            for row in rows:
                _, _, expiry = checked(row, source_id)
                if expiry and expiry <= now:
                    continue
                require(row["state"] == "VERIFIED", "Unverified object")
                media.verify_object(client, bucket, row["object_key"], row["byte_size"], row["sha256"])
        finally:
            client.close()
        db.read_only = not args.execute
        counts = reconcile(db, rows, source_id, args.execute)
        print(json.dumps({"dryRun":not args.execute, **counts}))


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        print("Cutover stopped. Check schema, project, manifest, verification and release gates.",
              type(error).__name__, file=sys.stderr)
        sys.exit(1)
