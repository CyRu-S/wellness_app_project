"""Application-only PostgreSQL backup/restore. Defaults to read-only inspection.

Requires psycopg 3 and PostgreSQL client tools matching the source major (17 today).
Credentials belong in protected pg_service.conf / PGPASSFILE, never arguments or output.
Use --help. A backup contains private data; keep it outside the repository with restrictive ACLs.
No schema cleanup, source writes, role creation, production cutover, or blob purge is performed.
"""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import psycopg
from psycopg import sql

TABLES = frozenset("activity_sessions daily_adherence_targets email_verification_otps flyway_schema_history health_profile_history meal_items meal_posts meals media_objects member_access_grants missed_events notification_events notification_preferences password_reset_otps plan_item_completions plan_items plans products push_deliveries push_devices user_profiles users water_logs".split())
OPTIONAL_TABLES = frozenset({"media_assets", "media_deletion_tasks", "account_email_outbox"})


def connect(service):
    if not re.fullmatch(r"[A-Za-z0-9_-]+", service):
        raise ValueError("Use a libpq service name, not a connection URI")
    connection = psycopg.connect(service=service, connect_timeout=8)
    connection.read_only = True
    connection.execute("SET LOCAL statement_timeout = '15s'")
    connection.execute("SET LOCAL lock_timeout = '2s'")
    if connection.execute("SHOW transaction_read_only").fetchone()[0] != "on":
        raise ValueError("Source inspection must run in an enforced read-only transaction")
    return connection


def identity(connection):
    return connection.execute("SELECT current_database(),inet_server_addr()::text,inet_server_port(),current_setting('server_version_num')::int").fetchone()


def inventory(connection, counts=False):
    tables = [r[0] for r in connection.execute("SELECT tablename FROM pg_tables WHERE schemaname='public' ORDER BY tablename")]
    result = {
        "serverMajor": identity(connection)[3] // 10000,
        "timeZone": connection.execute("SHOW timezone").fetchone()[0],
        "readOnly": True,
        "tables": tables,
        "unknownTables": sorted(set(tables)-TABLES-OPTIONAL_TABLES),
        "missingTables": sorted(TABLES-set(tables)),
        "extensions": connection.execute("SELECT extname,extversion FROM pg_extension ORDER BY extname").fetchall(),
        "sequences": connection.execute("SELECT sequencename FROM pg_sequences WHERE schemaname='public' ORDER BY sequencename").fetchall(),
        "foreignKeys": connection.execute("SELECT conrelid::regclass::text,conname,pg_get_constraintdef(oid) FROM pg_constraint WHERE contype='f' AND connamespace='public'::regnamespace ORDER BY 1,2").fetchall(),
        "ownersAndRls": connection.execute("SELECT tablename,tableowner,rowsecurity FROM pg_tables WHERE schemaname='public' ORDER BY tablename").fetchall(),
        "defaults": connection.execute("SELECT table_name,column_name,column_default FROM information_schema.columns WHERE table_schema='public' AND column_default IS NOT NULL ORDER BY 1,2").fetchall(),
        "routines": connection.execute("SELECT p.proname,pg_get_function_identity_arguments(p.oid) FROM pg_proc p WHERE p.pronamespace='public'::regnamespace ORDER BY 1,2").fetchall(),
        "triggers": connection.execute("SELECT event_object_table,trigger_name FROM information_schema.triggers WHERE trigger_schema='public' ORDER BY 1,2").fetchall(),
    }
    if "flyway_schema_history" in tables:
        result["flyway"] = connection.execute("SELECT version,description,type,checksum,success FROM public.flyway_schema_history ORDER BY installed_rank").fetchall()
    if counts:
        result["rowCounts"] = {table: connection.execute(sql.SQL("SELECT count(*) FROM public.{}").format(sql.Identifier(table))).fetchone()[0] for table in tables if table in TABLES | OPTIONAL_TABLES}
    return result


def require_application(information):
    if information["unknownTables"] or information["missingTables"]:
        raise ValueError("Application table manifest does not match; review the preflight before backup")
    if not information.get("flyway") or not all(row[4] for row in information["flyway"]):
        raise ValueError("Flyway history is missing or contains failures")
    if information["routines"] or information["triggers"]:
        raise ValueError("Public routines/triggers require an explicit portability review before using this backup tool")


def client_tool(directory, name, major):
    path = Path(directory).resolve() / (name + (".exe" if os.name == "nt" else ""))
    version = subprocess.run([str(path), "--version"], check=True, capture_output=True, text=True).stdout
    if not re.search(r"PostgreSQL\) " + str(major) + r"\.", version):
        raise ValueError("PostgreSQL client tools must match the source major")
    return path


def digest(path):
    hash_ = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024*1024), b""): hash_.update(block)
    return hash_.hexdigest()


def protect_file(path):
    if os.name != "nt":
        path.chmod(0o600)
        return
    script = "$ErrorActionPreference='Stop'; $p=$env:MR_CARE_BACKUP_PATH; $sid=[System.Security.Principal.WindowsIdentity]::GetCurrent().User; $item=Get-Item -LiteralPath $p; $acl=Get-Acl -LiteralPath $p; $acl.SetAccessRuleProtection($true,$false); foreach($entry in @($acl.Access)) { [void]$acl.RemoveAccessRuleSpecific($entry) }; $rule=[System.Security.AccessControl.FileSystemAccessRule]::new($sid,[System.Security.AccessControl.FileSystemRights]::FullControl,[System.Security.AccessControl.AccessControlType]::Allow); $acl.AddAccessRule($rule); $item.SetAccessControl($acl)"
    env=dict(os.environ);env["MR_CARE_BACKUP_PATH"]=str(path)
    # Windows PowerShell must load its own ACL module, even when called from pwsh.
    for name in list(env):
        if name.upper() == "PSMODULEPATH":
            del env[name]
    encoded=base64.b64encode(script.encode("utf-16le")).decode("ascii")
    subprocess.run(["powershell", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded],env=env,check=True,capture_output=True)


def run_tool(command, env):
    # Provider errors can echo connection strings. Do not print raw subprocess output.
    result = subprocess.run(command, env=env, capture_output=True)
    if result.returncode:
        raise ValueError("PostgreSQL client failed; preserve the source and inspect provider diagnostics privately")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["preflight", "backup", "restore"])
    parser.add_argument("--source-service", required=True)
    parser.add_argument("--target-service")
    parser.add_argument("--expected-source-db", required=True)
    parser.add_argument("--expected-target-db")
    parser.add_argument("--expected-target-host", help="Exact host from the target libpq service entry")
    parser.add_argument("--runtime-role", help="Existing non-superuser schema-owner role to own restored tables")
    parser.add_argument("--tools-dir")
    parser.add_argument("--archive", type=Path)
    parser.add_argument("--execute", action="store_true", help="Without this flag all actions are read-only dry runs")
    parser.add_argument("--writers-frozen", action="store_true", help="Operator confirms app, jobs and all other writers are stopped for the final snapshot")
    parser.add_argument("--reviewed-portability", action="store_true", help="Operator reviewed extensions, defaults, roles and policies in preflight")
    parser.add_argument("--counts", action="store_true", help="Optional exact counts, with per-statement time limits")
    args = parser.parse_args()
    with connect(args.source_service) as source:
        source_identity = identity(source)
        if source_identity[0] != args.expected_source_db:
            raise ValueError("Source database name does not match")
        info = inventory(source, args.counts)
    report = {"action": args.action, "dryRun": not args.execute, "source": info}
    if args.action == "preflight":
        print(json.dumps(report, indent=2)); return
    require_application(info)
    if not args.archive: raise ValueError("--archive is required")
    archive = args.archive.resolve()
    if archive.is_relative_to(Path(__file__).resolve().parents[2]):
        raise ValueError("Backups must be stored outside the repository")
    target_info = None
    if args.action == "restore":
        if not all([args.target_service,args.expected_target_db,args.expected_target_host,args.runtime_role]):
            raise ValueError("Restore requires explicit destination service, database, host and runtime role")
        with connect(args.target_service) as target:
            target_identity = identity(target)
            if target_identity[:3] == source_identity[:3] or args.target_service == args.source_service:
                raise ValueError("Source and destination must be separate databases")
            if target_identity[0] != args.expected_target_db or target.info.host != args.expected_target_host:
                raise ValueError("Destination identity does not match")
            if target_identity[3] < source_identity[3] // 10000 * 10000:
                raise ValueError("Destination major must not be older than source")
            if target.execute("SELECT count(*) FROM pg_class WHERE relnamespace='public'::regnamespace AND relkind IN ('r','p','v','m','S','f')").fetchone()[0]:
                raise ValueError("Destination public schema is not empty; no overwrite is allowed")
            if target.execute("SELECT count(*) FROM pg_proc WHERE pronamespace='public'::regnamespace").fetchone()[0]:
                raise ValueError("Destination public schema contains routines; refusing restore")
            role = target.execute("SELECT rolsuper,rolbypassrls FROM pg_roles WHERE rolname=%s",(args.runtime_role,)).fetchone()
            if role is None or any(role): raise ValueError("Runtime role must exist without superuser or BYPASSRLS")
            if not target.execute("SELECT pg_has_role(current_user,%s,'SET') AND has_schema_privilege(%s,'public','CREATE')",(args.runtime_role,args.runtime_role)).fetchone()[0]:
                raise ValueError("Restore connection cannot assume the runtime role or create application objects")
            target_info = {"serverMajor": target_identity[3]//10000,"emptyPublicSchema":True}
        if not archive.is_file(): raise ValueError("Archive does not exist")
        manifest_path=archive.with_suffix(archive.suffix+".json")
        manifest=json.loads(manifest_path.read_text(encoding="utf-8"))
        if digest(archive) != manifest["sha256"]: raise ValueError("Archive checksum does not match manifest")
        if manifest["source"]["tables"] != info["tables"]: raise ValueError("Archive table manifest differs from current source")
    elif archive.exists() or archive.with_suffix(archive.suffix+".json").exists():
        raise ValueError("Archive or manifest already exists; refusing overwrite")
    report["destination"] = target_info
    if not args.execute:
        print(json.dumps(report, indent=2)); return
    if not args.tools_dir or not args.writers_frozen or not args.reviewed_portability:
        raise ValueError("Execution requires tools directory, confirmed writer freeze and reviewed portability")
    major=info["serverMajor"]
    env=dict(os.environ);env["PGSERVICE"]=args.source_service if args.action=="backup" else args.target_service
    env["PGCONNECT_TIMEOUT"]="8"
    if args.action == "backup":
        tool=client_tool(args.tools_dir,"pg_dump",major)
        # pg_dump establishes its own repeatable-read read-only transaction.
        # Bound lock waits; do not inherit a target password or arbitrary PGOPTIONS.
        env["PGOPTIONS"]="-c default_transaction_read_only=on -c lock_timeout=2000"
        archive.parent.mkdir(parents=True,exist_ok=True)
        descriptor=os.open(archive,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600);os.close(descriptor)
        try:
            protect_file(archive)
            run_tool([str(tool),"--format=custom","--schema=public","--no-owner","--no-acl","--lock-wait-timeout=5s","--file",str(archive)],env)
            archive.with_suffix(archive.suffix+".json").write_text(json.dumps({"sha256":digest(archive),"source":info},indent=2),encoding="utf-8")
        except Exception:
            archive.unlink(missing_ok=True); raise
    else:
        tool=client_tool(args.tools_dir,"pg_restore",major)
        env.pop("PGOPTIONS",None)
        # Recheck emptiness immediately before restore; run this with the destination reserved exclusively.
        with connect(args.target_service) as target:
            if target.execute("SELECT count(*) FROM pg_class WHERE relnamespace='public'::regnamespace AND relkind IN ('r','p','v','m','S','f')").fetchone()[0]:
                raise ValueError("Destination changed since inspection; refusing restore")
        listing=subprocess.run([str(tool),"--list",str(archive)],env=env,capture_output=True,check=True).stdout.decode("utf-8")
        # Fresh PostgreSQL databases already contain public. Omit only that CREATE SCHEMA entry;
        # never drop the schema or ignore restore errors to work around the collision.
        filtered="\n".join(line for line in listing.splitlines() if not re.match(r"^\d+; \d+ \d+ SCHEMA - public ",line))+"\n"
        descriptor,toc_name=tempfile.mkstemp(prefix="mr-care-restore-",suffix=".toc")
        try:
            with os.fdopen(descriptor,"w",encoding="utf-8") as stream: stream.write(filtered)
            protect_file(Path(toc_name))
            run_tool([str(tool),"--dbname",f"service={args.target_service}","--no-owner","--no-acl","--exit-on-error","--single-transaction","--role",args.runtime_role,"--use-list",toc_name,str(archive)],env)
        finally: Path(toc_name).unlink(missing_ok=True)
        with connect(args.target_service) as target:
            restored=inventory(target, "rowCounts" in manifest["source"])
        if json.dumps(restored.get("flyway")) != json.dumps(manifest["source"].get("flyway")):
            raise ValueError("Restored Flyway history differs; do not switch application credentials")
        if "rowCounts" in manifest["source"] and restored.get("rowCounts") != manifest["source"]["rowCounts"]:
            raise ValueError("Restored row counts differ; do not switch application credentials")
    print(json.dumps({"action":args.action,"completed":True,"sourceUnchanged":True}))


if __name__ == "__main__":
    try: main()
    except (ValueError, OSError, psycopg.Error, KeyError, json.JSONDecodeError, subprocess.CalledProcessError):
        # Connection errors may contain passwords or private connection details.
        print("Migration operation refused or failed. Check identities, preflight, permissions and prerequisites privately; source was not modified.",file=sys.stderr)
        sys.exit(1)
