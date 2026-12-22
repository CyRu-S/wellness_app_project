"""Compare JVM profiles with an isolated multi-member HTTP workload, never production data.

Requires Python psutil and `mvn test-compile dependency:build-classpath
-Dmdep.outputFile=target/memory-classpath.txt -Dmdep.includeScope=test` from backend.
Run from backend: python scripts/memory_benchmark.py --profile baseline --label before
"""
import argparse
import json
import os
from pathlib import Path
import statistics
import subprocess
import threading
import time
import psutil
import http.client
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import urlsplit

parser = argparse.ArgumentParser()
parser.add_argument("--profile", choices=["railway", "baseline", "serial", "serial-c1", "g1-return"], default="baseline")
parser.add_argument("--label", default="probe")
parser.add_argument("--classes", default="target/classes")
parser.add_argument("--rounds", type=int, default=6)
parser.add_argument("--java", default=None)
parser.add_argument("--photo-bytes", type=int, default=128 * 1024)
parser.add_argument("--members", type=int, default=35, choices=range(1, 101), metavar="1..100")
parser.add_argument("--uploads", action="store_true")
parser.add_argument("--photos-only", action="store_true")
args = parser.parse_args()
root = Path(__file__).resolve().parents[1]
os.chdir(root)
classpath = os.pathsep.join([str((root / args.classes).resolve()), str(root / "target/test-classes"),
                           (root / "target/memory-classpath.txt").read_text().strip()])
flags = ["-Xms64m", "-Xmx192m", "-Xss512k", "-XX:MaxMetaspaceSize=128m",
         "-XX:ReservedCodeCacheSize=48m", "-XX:MaxDirectMemorySize=32m", "-XX:ActiveProcessorCount=2"]
if args.profile in ["serial", "serial-c1"]:
    flags[0] = "-Xms32m"
    flags += ["-XX:+UseSerialGC", "-XX:MinHeapFreeRatio=10", "-XX:MaxHeapFreeRatio=20", "-XX:-ShrinkHeapInSteps"]
    if args.profile == "serial-c1":
        flags += ["-XX:TieredStopAtLevel=1"]
elif args.profile == "g1-return":
    flags[0] = "-Xms32m"
    flags += ["-XX:+UseG1GC", "-XX:G1PeriodicGCInterval=15000", "-XX:G1PeriodicGCSystemLoadThreshold=0"]
output = root / "target/memory-benchmarks"
output.mkdir(exist_ok=True)
if args.profile == "railway":
    start = json.loads((root / "railpack.json").read_text())["deploy"]["startCommand"]
    flags = start.split()[1:start.split().index("-jar")]
log = output / f"{args.label}-{args.profile}.log"
samples, phases, workload = [], [], {}
state = {"phase": "startup"}
ready = threading.Event()
fixture_path = []
started = time.monotonic()
java_home = Path(os.environ.get("JAVA_HOME", ""))
java_binary = java_home / "bin" / ("java.exe" if os.name == "nt" else "java")
# Oracle's Windows PATH launcher spawns a child JVM. Launch JAVA_HOME directly
# so sampled RSS belongs to the application, not the tiny launcher process.
command = [args.java or (str(java_binary) if java_binary.is_file() else "java"), *flags,
           f"-Dbenchmark.members={args.members}", f"-Dbenchmark.photo-bytes={args.photo_bytes}",
           "-Dspring.devtools.restart.enabled=false", "-cp", classpath, "com.wellnessapp.MemoryBenchmark"]
with log.open("w", encoding="utf-8") as stream:
    process = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
    observed = psutil.Process(process.pid)

    def consume():
        for line in process.stdout:
            stream.write(line)
            stream.flush()
            if line.startswith("BENCHMARK_PHASE "):
                phase = json.loads(line.split(" ", 1)[1])
                state["phase"] = phase["phase"]
                phases.append(phase)
                print(json.dumps(phase), flush=True)
            elif line.startswith("BENCHMARK_RESULT "):
                workload.update(json.loads(line.split(" ", 1)[1]))
                print(json.dumps(workload), flush=True)
            elif line.startswith("BENCHMARK_READY "):
                fixture_path.append(Path(json.loads(line.split(" ", 1)[1])["fixture"]))
                ready.set()

    reader = threading.Thread(target=consume, daemon=True)
    reader.start()
    def sample():
        while process.poll() is None:
            try:
                memory = observed.memory_info()
                cpu = observed.cpu_times()
                samples.append({"seconds": round(time.monotonic() - started, 2), "phase": state["phase"],
                                "rssBytes": memory.rss, "privateBytes": getattr(memory, "private", None),
                                "cpuSeconds": cpu.user + cpu.system})
            except psutil.NoSuchProcess:
                break
            time.sleep(0.25)

    sampler = threading.Thread(target=sample, daemon=True)
    sampler.start()
    try:
        deadline = time.monotonic() + 120
        while not ready.wait(0.5):
            if process.poll() is not None or time.monotonic() > deadline:
                raise RuntimeError(f"Server did not start; see {log}")
        fixture = json.loads(fixture_path[0].read_text())
        address = urlsplit(fixture["base"])
        local = threading.local()

        def read(path, token):
            for attempt in range(2):
                if not getattr(local, "connection", None):
                    local.connection = http.client.HTTPConnection(address.hostname, address.port, timeout=20)
                try:
                    headers = {"Authorization": f"Bearer {token}"}
                    if path == "/profile/photo":
                        import base64
                        png = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=")
                        headers["Content-Type"] = "multipart/form-data; boundary=probe"
                        body = b'--probe\r\nContent-Disposition: form-data; name="image"; filename="test.png"\r\nContent-Type: image/png\r\n\r\n' + png + b"\r\n--probe--\r\n"
                        local.connection.request("PUT", address.path + path, body, headers)
                    else:
                        local.connection.request("GET", address.path + path, headers=headers)
                    response = local.connection.getresponse()
                    while chunk := response.read(64 * 1024):
                        if state["phase"] == "load": sizes.append(len(chunk))
                    return response.status
                except (http.client.HTTPException, OSError):
                    local.connection.close(); local.connection = None
                    if attempt: raise

        def phase(name):
            process.stdin.write(name + "\n"); process.stdin.flush()
            limit = time.monotonic() + 10
            while state["phase"] != name and time.monotonic() < limit:
                time.sleep(0.01)

        for path in ["/admin/workspace", "/admin/members", "/admin/attention"]:
            if read(path, fixture["adminToken"]) != 200: raise RuntimeError("Warmup failed")
        for path in ["/dashboard", "/meals/today", "/plans/today", "/leaderboard", "/notifications", "/profile", "/meal-posts"]:
            if read(path, fixture["members"][0]["token"]) != 200: raise RuntimeError("Warmup failed")
        phase("idle"); time.sleep(20)
        durations, errors, sizes = [], [], []
        phase("load"); began = time.monotonic()

        def member_reads(member, gate):
            gate.wait(timeout=20)
            paths = [f'/meal-posts/{member["photoId"]}/image'] if args.photos_only else ["/dashboard", "/meals/today", "/plans/today", "/leaderboard", "/notifications", "/profile", "/meal-posts", f'/meal-posts/{member["photoId"]}/image']
            if args.uploads and member["photoId"] % 5 == 0:
                paths.insert(0, "/profile/photo")
            for path in paths:
                start = time.monotonic()
                try:
                    status = read(path, member["token"])
                    if status != 200: errors.append((path,status))
                except Exception as error: errors.append(type(error).__name__)
                durations.append((time.monotonic() - start) * 1000)

        with ThreadPoolExecutor(max_workers=args.members) as executor:
            for _ in range(args.rounds):
                gate = threading.Barrier(args.members)
                tasks = [executor.submit(member_reads, member, gate) for member in fixture["members"]]
                for task in tasks: task.result(timeout=60)
                if read("/admin/workspace", fixture["adminToken"]) != 200: errors.append("admin")
        ordered = sorted(durations)
        if errors: print("Failures:", errors[:10])
        workload["responseBodyBytes"] = sum(sizes)
        workload.update({"requests": len(ordered), "failures": len(errors), "p50Ms": round(statistics.median(ordered), 2),
                         "p95Ms": round(ordered[int(len(ordered) * .95)], 2), "maxMs": round(max(ordered), 2),
                         "elapsedMs": round((time.monotonic() - began) * 1000, 2)})
        print(json.dumps(workload), flush=True)
        phase("recovery"); time.sleep(30); phase("finished")
        process.stdin.close()
        process.wait(timeout=30)
    finally:
        if process.poll() is None: process.terminate(); process.wait(timeout=15)
        for path in fixture_path: path.unlink(missing_ok=True)
    reader.join(timeout=10)
result = {"members": args.members, "uploads": args.uploads, "profile": args.profile, "label": args.label, "classes": args.classes, "rounds": args.rounds, "jvmFlags": flags, "exitCode": process.wait(),
          "runtime": subprocess.check_output([command[0], "-version"], stderr=subprocess.STDOUT, text=True).splitlines()[0],
          "photoBytes": args.photo_bytes, "photosOnly": args.photos_only,
          "workload": workload, "phases": phases, "samples": samples, "memory": {}}
for name in ["startup", "idle", "load", "recovery"]:
    group = [s["rssBytes"] for s in samples if s["phase"] == name]
    if group:
        result["memory"][name] = {"meanMiB": round(statistics.mean(group) / 1024**2, 2),
                                  "peakMiB": round(max(group) / 1024**2, 2), "endMiB": round(group[-1] / 1024**2, 2)}
if samples:
    result["cpuSeconds"] = round(samples[-1]["cpuSeconds"], 2)
target = output / f"{args.label}-{args.profile}.json"
target.write_text(json.dumps(result, indent=2), encoding="utf-8")
print(json.dumps({k: v for k, v in result.items() if k not in ["samples", "phases", "jvmFlags"]}), flush=True)
if result["exitCode"] or workload.get("failures", 1):
    raise SystemExit(f"Benchmark failed; see {log}")
