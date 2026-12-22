"""Read-only source to S3 image transfer, with a private resumable SQLite manifest.

Defaults to dry-run. Copies only meals younger than retention-days plus profile photos.
Never updates/deletes source data. Apply the verified manifest only to an isolated restored DB.
Credentials: ignored S3 env file; libpq service or ignored Spring datasource properties.
Dependencies: psycopg[binary], boto3. Use --help; do not put credentials in command arguments.
"""
import argparse
import contextlib
from datetime import datetime, timezone, timedelta
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3
import sys
import tempfile
import uuid
import psycopg

NAMESPACE=uuid.UUID("acb6e858-8ca2-4c91-a84e-f974fa68ef35")
MAX_BYTES=10*1024*1024


def env_file(path):
    values={}
    for line in path.read_text(encoding="utf-8-sig").splitlines():
        if not line.strip() or line.lstrip().startswith("#"): continue
        key,value=line.split("=",1)
        values[key.strip()]=value.strip().strip('"').strip("'")
    return values


def properties(path):
    # Parse Java property escapes without decoding UTF-8 values a second time.
    def unescape(value):
        return re.sub(r"\\(u[0-9a-fA-F]{4}|.)",lambda m: chr(int(m[1][1:],16)) if m[1].startswith("u") else {"n":"\n","r":"\r","t":"\t","f":"\f"}.get(m[1],m[1]),value)
    result={};continued=""
    for line in path.read_text(encoding="utf-8-sig").splitlines():
        line=continued+line.lstrip() if continued else line
        if not line.strip() or line.lstrip().startswith(("#","!")):continue
        if (len(line)-len(line.rstrip("\\")))%2:
            continued=line[:-1];continue
        continued=""
        pair=re.split(r"(?<!\\)[=:]",line,maxsplit=1)
        if len(pair)==2:result[unescape(pair[0].strip())]=unescape(pair[1].strip())
    return result


def source_connect(args):
    if args.source_service:
        connection=psycopg.connect(service=args.source_service,connect_timeout=8)
    else:
        from urllib.parse import urlsplit,parse_qs,unquote
        settings=properties(args.source_properties)
        raw=settings.get("spring.datasource.url","")
        if not raw.startswith("jdbc:postgresql://"):raise ValueError("Expected explicit PostgreSQL datasource settings")
        url=urlsplit(raw[5:]);query=parse_qs(url.query)
        connection=psycopg.connect(host=url.hostname,port=url.port or 5432,dbname=unquote(url.path.lstrip("/")),
                user=settings["spring.datasource.username"],password=settings["spring.datasource.password"],
                sslmode=query.get("sslmode",["require"])[0],connect_timeout=8)
    connection.read_only=True
    return connection


@contextlib.contextmanager
def read_transaction(connection):
    with connection.transaction():
        connection.execute("SET LOCAL statement_timeout='15s'")
        connection.execute("SET LOCAL lock_timeout='2s'")
        if connection.execute("SHOW transaction_read_only").fetchone()[0]!="on":raise ValueError("Source must be read-only")
        yield


def identity(connection):
    with read_transaction(connection):
        host=connection.info.host
        db,major=connection.execute("SELECT current_database(),current_setting('server_version_num')::int/10000").fetchone()
        fingerprint=hashlib.sha256(f"{host}:{connection.info.port}/{db}".encode()).hexdigest()
        return fingerprint,major


def batches(connection,purpose,after,batch_size,cutoff):
    # Metadata only: no BYTEA in a batch. The cutoff is checked again before upload and attachment.
    with read_transaction(connection):
        if purpose=="MEAL":
            return connection.execute("SELECT p.id,p.user_id,p.media_key,p.media_content_type,p.posted_at,octet_length(o.content) FROM meal_posts p LEFT JOIN media_objects o ON o.media_key=p.media_key WHERE p.media_key IS NOT NULL AND p.id>%s AND p.posted_at>%s AND p.posted_at<=CURRENT_TIMESTAMP ORDER BY p.id LIMIT %s",(after,cutoff,batch_size)).fetchall()
        return connection.execute("SELECT p.id,p.user_id,p.photo_media_key,p.photo_content_type,u.created_at,octet_length(o.content) FROM user_profiles p JOIN users u ON u.id=p.user_id LEFT JOIN media_objects o ON o.media_key=p.photo_media_key WHERE p.photo_media_key IS NOT NULL AND p.id>%s ORDER BY p.id LIMIT %s",(after,batch_size)).fetchall()


def create_ledger(path,source_id,days):
    if path.resolve().is_relative_to(Path(__file__).resolve().parents[2]):raise ValueError("Store the manifest outside the repository")
    path.parent.mkdir(parents=True,exist_ok=True)
    if not path.exists():
        descriptor=os.open(path,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600);os.close(descriptor)
    # Protect even an existing empty file left by interruption before SQLite initialization.
    import runpy
    protect=runpy.run_path(str(Path(__file__).with_name("postgres_migration.py")))["protect_file"]
    protect(path)
    db=sqlite3.connect(path)
    db.execute("PRAGMA journal_mode=DELETE")
    db.execute("CREATE TABLE IF NOT EXISTS settings (name TEXT PRIMARY KEY,value TEXT NOT NULL)")
    db.execute("CREATE TABLE IF NOT EXISTS images (association TEXT PRIMARY KEY,purpose TEXT NOT NULL,row_id INTEGER NOT NULL,owner_id INTEGER NOT NULL,legacy_key TEXT NOT NULL,object_key TEXT NOT NULL,content_type TEXT NOT NULL,original_created_at TEXT NOT NULL,expires_at TEXT,byte_size INTEGER,sha256 TEXT,state TEXT NOT NULL,verified_at TEXT,safe_error TEXT)")
    for key,value in {"source":source_id,"retention_days":str(days),"format":"1"}.items():
        existing=db.execute("SELECT value FROM settings WHERE name=?",(key,)).fetchone()
        if existing and existing[0]!=value:raise ValueError("Manifest does not match the source or policy")
        db.execute("INSERT OR IGNORE INTO settings(name,value) VALUES (?,?)",(key,value))
    db.commit();return db


def s3_client(path):
    import boto3
    from botocore.config import Config
    values=env_file(path)
    required=["S3_ENDPOINT","S3_REGION","S3_BUCKET","S3_ACCESS_KEY_ID","S3_SECRET_ACCESS_KEY"]
    if any(not values.get(k) for k in required):raise ValueError("S3 credentials are incomplete")
    from urllib.parse import urlsplit
    endpoint=urlsplit(values["S3_ENDPOINT"])
    supabase = (endpoint.hostname or "").endswith(".storage.supabase.co") and endpoint.path == "/storage/v1/s3" and values.get("S3_PATH_STYLE","").lower()=="true"
    if endpoint.username or endpoint.password or endpoint.query or endpoint.fragment or (endpoint.path not in ("","/") and not supabase):
        raise ValueError("S3 endpoint must be an origin or path-style Supabase Storage URL")
    if endpoint.scheme!="https" and not (endpoint.scheme=="http" and endpoint.hostname in {"localhost","127.0.0.1"}):raise ValueError("HTTPS is required")
    style="path" if values.get("S3_PATH_STYLE","false").lower()=="true" else "virtual"
    client=boto3.client("s3",endpoint_url=values["S3_ENDPOINT"],region_name=values["S3_REGION"],
        aws_access_key_id=values["S3_ACCESS_KEY_ID"],aws_secret_access_key=values["S3_SECRET_ACCESS_KEY"],
        config=Config(connect_timeout=3,read_timeout=10,retries={"max_attempts":2,"mode":"standard"},
            s3={"addressing_style":style},request_checksum_calculation="when_required",response_checksum_validation="when_required"))
    return client,values["S3_BUCKET"]


def verify_object(client,bucket,key,size,digest):
    head=client.head_object(Bucket=bucket,Key=key)
    if head["ContentLength"]!=size:raise ValueError("Remote size differs")
    hash_=hashlib.sha256();received=0
    body=client.get_object(Bucket=bucket,Key=key)["Body"]
    try:
        for block in iter(lambda: body.read(64*1024),b""):
            received+=len(block)
            if received>MAX_BYTES:raise ValueError("Remote object exceeds the size limit")
            hash_.update(block)
    finally:body.close()
    if received!=size or hash_.hexdigest()!=digest:raise ValueError("Remote checksum differs")


def copy_one(connection,ledger,client,bucket,source_id,purpose,row,days):
    row_id,owner_id,legacy_key,content_type,created,size=row
    if size is None or size<1 or size>MAX_BYTES:raise ValueError("Legacy object is missing or exceeds the limit")
    if content_type not in {"image/jpeg","image/png","image/webp"}:raise ValueError("Unsupported legacy content type")
    expires=created+timedelta(days=days) if purpose=="MEAL" else None
    if expires and expires<=datetime.now(timezone.utc):return "expired"
    association=f"{source_id}:{purpose}:{row_id}:{legacy_key}"
    identifier=uuid.uuid5(NAMESPACE,association)
    extension={"image/jpeg":"jpg","image/png":"png","image/webp":"webp"}[content_type]
    key=f"{identifier}.{extension}"
    with read_transaction(connection):
        result=connection.execute("SELECT content FROM media_objects WHERE media_key=%s AND octet_length(content)<=%s",(legacy_key,MAX_BYTES)).fetchone()
        if result is None:raise ValueError("Legacy object disappeared")
        data=bytes(result[0])
    if len(data)!=size:raise ValueError("Legacy object size changed")
    digest=hashlib.sha256(data).hexdigest()
    prior=ledger.execute("SELECT state,sha256,object_key FROM images WHERE association=?",(association,)).fetchone()
    if prior and prior[1] and prior[1]!=digest:raise ValueError("Immutable source bytes changed; refusing overwrite")
    ledger.execute("INSERT INTO images(association,purpose,row_id,owner_id,legacy_key,object_key,content_type,original_created_at,expires_at,byte_size,sha256,state) VALUES (?,?,?,?,?,?,?,?,?,?,?,'PENDING') ON CONFLICT(association) DO UPDATE SET state='PENDING',safe_error=NULL",
            (association,purpose,row_id,owner_id,legacy_key,key,content_type,created.isoformat(),expires.isoformat() if expires else None,size,digest));ledger.commit()
    try:
        # A crash after PUT is resumable: inspect and verify before any retry upload.
        present=False
        try:
            head=client.head_object(Bucket=bucket,Key=key)
            if head["ContentLength"]!=size or head.get("Metadata",{}).get("sha256")!=digest:raise ValueError("Destination key already has different content")
            present=True
        except client.exceptions.ClientError as error:
            if str(error.response.get("Error",{}).get("Code")) not in {"404","NoSuchKey","NotFound"}:raise
        if not present:
            if expires and expires<=datetime.now(timezone.utc):
                ledger.execute("UPDATE images SET state='EXPIRED' WHERE association=?",(association,));ledger.commit();return "expired"
            with tempfile.TemporaryFile() as file:
                file.write(data);file.seek(0)
                client.put_object(Bucket=bucket,Key=key,Body=file,ContentLength=size,ContentType=content_type,Metadata={"sha256":digest})
        del data
        verify_object(client,bucket,key,size,digest)
        ledger.execute("UPDATE images SET state='VERIFIED',verified_at=?,safe_error=NULL WHERE association=?",(datetime.now(timezone.utc).isoformat(),association));ledger.commit()
        return "verified"
    except Exception:
        ledger.execute("UPDATE images SET state='FAILED',safe_error='TRANSFER_RETRY' WHERE association=?",(association,));ledger.commit();raise


def transfer(args):
    with source_connect(args) as source:
        source_id,major=identity(source)
        client=bucket=ledger=None
        if args.execute:
            if not args.manifest or not args.s3_env:raise ValueError("Execution requires S3 env and a manifest path")
            ledger=create_ledger(args.manifest,source_id,args.retention_days);client,bucket=s3_client(args.s3_env)
            with read_transaction(source):
                server=source.execute("SELECT oid::text,inet_server_addr()::text,inet_server_port() FROM pg_database WHERE datname=current_database()").fetchone()
            server_id=hashlib.sha256(json.dumps(server).encode()).hexdigest()
            existing=ledger.execute("SELECT value FROM settings WHERE name='source_server'").fetchone()
            if existing and existing[0]!=server_id:raise ValueError("Source server identity changed; review the manifest")
            ledger.execute("INSERT OR IGNORE INTO settings VALUES ('source_server',?)",(server_id,));ledger.commit()
            # Bind a resumable manifest to the exact bucket endpoint and name, without storing credentials.
            target_id=hashlib.sha256(f"{client.meta.endpoint_url}/{bucket}".encode()).hexdigest()
            old=ledger.execute("SELECT value FROM settings WHERE name='target'").fetchone()
            if old and old[0]!=target_id:raise ValueError("Manifest belongs to a different bucket")
            ledger.execute("INSERT OR IGNORE INTO settings VALUES ('target',?)",(target_id,));ledger.commit()
        counts={"eligibleMeals":0,"profiles":0,"verified":0,"expiredDuringRun":0,"failed":0}
        processed=0
        try:
            for purpose in ["MEAL","PROFILE"]:
                cursor_key="cursor_"+purpose
                saved=ledger.execute("SELECT value FROM settings WHERE name=?",(cursor_key,)).fetchone() if ledger else None
                after=int(saved[0]) if saved else 0
                while processed<args.max_objects:
                    rows=batches(source,purpose,after,min(args.batch_size,args.max_objects-processed),datetime.now(timezone.utc)-timedelta(days=args.retention_days))
                    if not rows:break
                    for row in rows:
                        after=row[0];processed+=1
                        counts["eligibleMeals" if purpose=="MEAL" else "profiles"]+=1
                        if args.execute:
                            try:
                                result=copy_one(source,ledger,client,bucket,source_id,purpose,row,args.retention_days)
                                counts["verified" if result=="verified" else "expiredDuringRun"]+=1
                                ledger.execute("INSERT INTO settings(name,value) VALUES (?,?) ON CONFLICT(name) DO UPDATE SET value=excluded.value",(cursor_key,str(after)));ledger.commit()
                            except Exception:
                                counts["failed"]+=1
                                raise ValueError("Transfer interrupted; the same manifest resumes at the failed association")
                if ledger and processed<args.max_objects:
                    ledger.execute("INSERT INTO settings(name,value) VALUES (?,?) ON CONFLICT(name) DO UPDATE SET value=excluded.value",("done_"+purpose,"1"));ledger.commit()
            if ledger and processed<args.max_objects:
                # A completed sweep restarts from zero next time to discover newer posts/profile versions.
                ledger.execute("DELETE FROM settings WHERE name LIKE 'cursor_%' OR name LIKE 'done_%'");ledger.commit()
            print(json.dumps({"dryRun":not args.execute,"sourceMajor":major,"sourceReadOnly":True,"counts":counts,"limitReached":processed>=args.max_objects,"sourceModified":False}))
            if counts["failed"]:raise ValueError("Some transfers failed; rerun the same manifest")
        finally:
            if ledger:ledger.close()
            if client:client.close()


def apply_manifest(args):
    if not all([args.manifest,args.target_service,args.expected_target_host,args.expected_target_db]):raise ValueError("Explicit restored destination and manifest are required")
    ledger=sqlite3.connect(f"file:{args.manifest.resolve().as_posix()}?mode=ro",uri=True);ledger.row_factory=sqlite3.Row
    manifest_settings=dict(ledger.execute("SELECT name,value FROM settings"))
    source_id=manifest_settings["source"]
    for row in ledger.execute("SELECT state,expires_at FROM images WHERE state IN ('PENDING','FAILED')"):
        if row[1] is None or datetime.fromisoformat(row[1])>datetime.now(timezone.utc):raise ValueError("Manifest still has incomplete eligible transfers")
    client=bucket=None
    if args.execute:
        if not args.s3_env:raise ValueError("Apply requires S3 settings for a fresh remote verification")
        client,bucket=s3_client(args.s3_env)
        if hashlib.sha256(f"{client.meta.endpoint_url}/{bucket}".encode()).hexdigest()!=manifest_settings['target']:raise ValueError("Bucket does not match the manifest")
    target=psycopg.connect(service=args.target_service,connect_timeout=8)
    target.read_only=not args.execute
    try:
        host,port,db=target.info.host,target.info.port,target.info.dbname
        if host!=args.expected_target_host or db!=args.expected_target_db:raise ValueError("Destination identity differs")
        if hashlib.sha256(f"{host}:{port}/{db}".encode()).hexdigest()==source_id:raise ValueError("Never apply a manifest to its source")
        if args.execute and not args.restored_destination:raise ValueError("Only an exclusively reserved restored destination may be changed")
        with target.transaction():
            server=target.execute("SELECT oid::text,inet_server_addr()::text,inet_server_port() FROM pg_database WHERE datname=current_database()").fetchone()
            if hashlib.sha256(json.dumps(server).encode()).hexdigest()==manifest_settings.get('source_server'):raise ValueError("Destination resolves to the source server/database")
            if not target.execute("SELECT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema='public' AND table_name='media_assets' AND column_name='legacy_key')").fetchone()[0]:raise ValueError("Destination must have Phase4 migrations applied")
        applied=skipped=0
        for row in ledger.execute("SELECT * FROM images WHERE state='VERIFIED' ORDER BY association"):
            expired=row["expires_at"] and datetime.fromisoformat(row["expires_at"])<=datetime.now(timezone.utc)
            if expired:skipped+=1;continue
            if client:verify_object(client,bucket,row['object_key'],row['byte_size'],row['sha256'])
            table,key_col,asset_col,legacy_col=("meal_posts","media_key","media_asset_id","legacy_media_key") if row["purpose"]=="MEAL" else ("user_profiles","photo_media_key","photo_asset_id","legacy_photo_media_key")
            # These SQL identifiers come only from the two fixed branches above.
            with target.transaction():
                target.execute("SET LOCAL lock_timeout='2s'");target.execute("SET LOCAL statement_timeout='15s'")
                current=target.execute(f"SELECT user_id,{key_col},{asset_col}"+(",posted_at" if row["purpose"]=="MEAL" else "")+f" FROM {table} WHERE id=%s"+(" FOR UPDATE" if args.execute else ""),(row["row_id"],)).fetchone()
                if current is None or current[0]!=row["owner_id"] or current[1] not in {row["legacy_key"],row["object_key"]}:skipped+=1;continue
                if row["purpose"]=="MEAL" and current[3]!=datetime.fromisoformat(row["original_created_at"]):raise ValueError("Original posting timestamp changed")
                if not args.execute:applied+=1;continue
                identifier=uuid.UUID(row["object_key"].split(".")[0]);now=datetime.now(timezone.utc)
                target.execute("INSERT INTO media_assets(id,owner_user_id,purpose,backend,state,object_key,content_type,byte_size,sha256,original_created_at,expires_at,created_at,updated_at,legacy_key) VALUES (%s,%s,%s,'S3','READY',%s,%s,%s,%s,%s,%s,%s,%s,%s) ON CONFLICT(id) DO NOTHING",(identifier,row["owner_id"],row["purpose"],row["object_key"],row["content_type"],row["byte_size"],row["sha256"],datetime.fromisoformat(row["original_created_at"]),datetime.fromisoformat(row["expires_at"]) if row["expires_at"] else None,now,now,row["legacy_key"]))
                asset=target.execute("SELECT object_key,sha256,state FROM media_assets WHERE id=%s",(identifier,)).fetchone()
                if asset!=(row["object_key"],row["sha256"],"READY"):raise ValueError("Conflicting destination asset")
                target.execute(f"UPDATE {table} SET {key_col}=%s,{asset_col}=%s,{legacy_col}=COALESCE({legacy_col},%s) WHERE id=%s",(row["object_key"],identifier,row["legacy_key"],row["row_id"]))
                applied+=1
        print(json.dumps({"dryRun":not args.execute,"associations":applied,"skipped":skipped,"sourceModified":False}))
    finally:
        target.close();ledger.close()
        if client:client.close()


def prune_manifest(args):
    # Only expired, manifest-owned MEAL objects without any live database association.
    if not all([args.manifest,args.target_service,args.expected_target_host,args.expected_target_db,args.s3_env]):raise ValueError("Prune requires a manifest, bucket and explicit restored destination")
    if args.execute and not args.restored_destination:raise ValueError("Reserve the restored destination before cleanup")
    ledger=sqlite3.connect(f"file:{args.manifest.resolve().as_posix()}?mode={'rw' if args.execute else 'ro'}",uri=True);ledger.row_factory=sqlite3.Row
    settings=dict(ledger.execute("SELECT name,value FROM settings"));client,bucket=s3_client(args.s3_env)
    target=psycopg.connect(service=args.target_service,connect_timeout=8);target.read_only=True
    try:
        if target.info.host!=args.expected_target_host or target.info.dbname!=args.expected_target_db:raise ValueError("Destination differs")
        if hashlib.sha256(f"{client.meta.endpoint_url}/{bucket}".encode()).hexdigest()!=settings['target']:raise ValueError("Bucket differs")
        with read_transaction(target):
            server=target.execute("SELECT oid::text,inet_server_addr()::text,inet_server_port() FROM pg_database WHERE datname=current_database()").fetchone()
            if hashlib.sha256(json.dumps(server).encode()).hexdigest()==settings.get('source_server'):raise ValueError("Never prune using the live source")
        deleted=protected=0
        for row in ledger.execute("SELECT * FROM images WHERE purpose='MEAL' AND expires_at IS NOT NULL AND state<>'DELETED' ORDER BY association"):
            if datetime.fromisoformat(row['expires_at'])>datetime.now(timezone.utc):continue
            expected=uuid.uuid5(NAMESPACE,row['association'])
            if not row['object_key'].startswith(str(expected)+'.'):raise ValueError("Manifest key is not owned by its association")
            with read_transaction(target):
                refs=target.execute("SELECT (SELECT count(*) FROM meal_posts WHERE media_key=%s)+(SELECT count(*) FROM user_profiles WHERE photo_media_key=%s)",(row['object_key'],row['object_key'])).fetchone()[0]
            if refs:protected+=1;continue
            if args.execute:
                try:verify_object(client,bucket,row['object_key'],row['byte_size'],row['sha256'])
                except client.exceptions.ClientError as error:
                    if str(error.response.get('Error',{}).get('Code')) not in {'404','NoSuchKey','NotFound'}:raise
                else:client.delete_object(Bucket=bucket,Key=row['object_key'])
                ledger.execute("UPDATE images SET state='DELETED' WHERE association=?",(row['association'],));ledger.commit()
            deleted+=1
            if deleted>=args.max_objects:break
        print(json.dumps({'dryRun':not args.execute,'expiredUnattachedObjects':deleted,'protectedReferences':protected,'sourceModified':False}))
    finally:target.close();client.close();ledger.close()


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action",choices=["transfer","apply","prune"])
    source=parser.add_mutually_exclusive_group()
    source.add_argument("--source-service");source.add_argument("--source-properties",type=Path)
    parser.add_argument("--s3-env",type=Path);parser.add_argument("--manifest",type=Path)
    parser.add_argument("--execute",action="store_true")
    parser.add_argument("--retention-days",type=int,default=7)
    parser.add_argument("--batch-size",type=int,default=50)
    parser.add_argument("--max-objects",type=int,default=10000,help="Maximum associations per transfer sweep or orphan prune; application uses one association per transaction")
    parser.add_argument("--target-service");parser.add_argument("--expected-target-host");parser.add_argument("--expected-target-db")
    parser.add_argument("--restored-destination",action="store_true")
    args=parser.parse_args()
    if not 1<=args.retention_days<=365 or not 1<=args.batch_size<=100 or not 1<=args.max_objects<=100000:raise ValueError("Invalid bounds")
    if args.action=="transfer":
        if not (args.source_service or args.source_properties):raise ValueError("A read-only source configuration is required")
        transfer(args)
    elif args.action=="apply":apply_manifest(args)
    else:prune_manifest(args)


if __name__=="__main__":
    try:main()
    except Exception:
        print("Media migration refused or incomplete. Check private configuration, source/destination identities and the manifest; source data was not modified.",file=sys.stderr)
        sys.exit(1)
