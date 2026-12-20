#!/usr/bin/env python3
"""
RAG Hub - performance workload driver (CSC411 deliverable E).

Standard library only. Runs four workloads against a running RAG Hub instance
and writes raw per-request measurements plus a per-level summary.

  W1 api_mix     Authenticated conversation CRUD mix at 1/5/10/25/50 virtual users
  W2 login       BCrypt login throughput at 1/5/10/25 virtual users
  W3 pagination  Cursor pagination latency on 100 / 1k / 10k / 100k-message
                 conversations, WITH and WITHOUT idx_messages_conversation_created
  W4 rate_limit  50 concurrent requests from ONE client IP (Bucket4j 10/min)

Client IPs: the SUT rate-limits each client IP to 10 requests/minute
(IpRateLimitingFilter, keyed on request.getRemoteAddr()). To measure capacity
without disabling that filter, W1-W3 bind every request to its own loopback
source address (127.x.y.z), i.e. each request is a distinct simulated client.
The limiter still runs on every request (Redis bucket lookup included); it just
never blocks. W4 deliberately uses one fixed address to measure enforcement.

Usage:
  python3 performance/loadtest.py --base-url http://127.0.0.1:8090 \
      --server-pid <java pid> --pg-container perf-pg --out deliverbals/evidence/performance
"""
import argparse
import csv
import gzip
import http.client
import itertools
import json
import os
import platform
import statistics
import subprocess
import threading
import time
import uuid
from datetime import datetime, timedelta, timezone
from urllib.parse import urlparse

PASSWORD = "Perf#Pass123"

# ---------------------------------------------------------------- client ----

_ip_counter = itertools.count(1)
_ip_lock = threading.Lock()


def next_ip():
    """Unique loopback source address per call: 127.b.c.d (d in 1..254)."""
    with _ip_lock:
        n = next(_ip_counter)
    d = n % 254 + 1
    c = (n // 254) % 256
    b = (n // (254 * 256)) % 254 + 1
    return f"127.{b}.{c}.{d}"


class Target:
    def __init__(self, base_url):
        u = urlparse(base_url)
        self.host, self.port = u.hostname, u.port or 80

    def call(self, method, path, body=None, cookie=None, source_ip=None, timeout=30):
        """Returns (status, latency_ms, headers, body_bytes). Latency covers connect + request + full response."""
        headers = {"Accept": "application/json"}
        data = None
        if body is not None:
            data = json.dumps(body).encode()
            headers["Content-Type"] = "application/json"
        if cookie:
            headers["Cookie"] = cookie
        src = (source_ip or next_ip(), 0)
        t0 = time.perf_counter()
        conn = http.client.HTTPConnection(self.host, self.port, timeout=timeout, source_address=src)
        try:
            conn.request(method, path, body=data, headers=headers)
            resp = conn.getresponse()
            payload = resp.read()
            status, hdrs = resp.status, resp.getheaders()
        except Exception as e:  # network-level failure counts as an error sample
            status, hdrs, payload = 0, [], str(e).encode()
        finally:
            conn.close()
        return status, (time.perf_counter() - t0) * 1000.0, hdrs, payload


def access_cookie(headers):
    for k, v in headers:
        if k.lower() == "set-cookie" and v.startswith("accessToken="):
            return v.split(";", 1)[0]
    return None


# ------------------------------------------------------------- recording ----

class Recorder:
    FIELDS = ["workload", "level", "variant", "endpoint", "method", "status", "latency_ms", "t_offset_s"]

    def __init__(self):
        self.rows = []
        self.lock = threading.Lock()

    def add(self, **row):
        with self.lock:
            self.rows.append(row)


def cpu_seconds(pid):
    """utime+stime of the server process in seconds (Linux /proc)."""
    if not pid:
        return None
    with open(f"/proc/{pid}/stat") as f:
        parts = f.read().rsplit(")", 1)[1].split()
    return (int(parts[11]) + int(parts[12])) / os.sysconf("SC_CLK_TCK")


def rss_mb(pid):
    if not pid:
        return None
    with open(f"/proc/{pid}/status") as f:
        for line in f:
            if line.startswith("VmRSS:"):
                return int(line.split()[1]) / 1024
    return None


def pct(values, p):
    if not values:
        return float("nan")
    s = sorted(values)
    k = (len(s) - 1) * p / 100.0
    f, c = int(k), min(int(k) + 1, len(s) - 1)
    return s[f] + (s[c] - s[f]) * (k - f)


# ----------------------------------------------------------------- setup ----

def register_users(t, n, tag):
    users = []
    for i in range(n):
        email = f"perf-{tag}-{i}-{uuid.uuid4().hex[:6]}@example.com"
        uname = f"perf{tag}{i}{uuid.uuid4().hex[:6]}"
        st, _, hdrs, body = t.call("POST", "/api/v1/auth/register", {
            "email": email, "username": uname, "password": PASSWORD, "confirmPassword": PASSWORD})
        if st != 201:
            raise SystemExit(f"register failed: {st} {body[:200]!r}")
        users.append({"email": email, "cookie": access_cookie(hdrs),
                      "id": json.loads(body)["user"]["id"]})
    return users


def run_closed_loop(vus, duration_s, warmup_s, iteration):
    """Run `iteration(vu_index, measuring_flag_getter)` in `vus` threads for warmup+duration seconds."""
    stop_at = time.perf_counter() + warmup_s + duration_s
    measure_from = time.perf_counter() + warmup_s

    def worker(i):
        while time.perf_counter() < stop_at:
            iteration(i, lambda: time.perf_counter() >= measure_from)

    threads = [threading.Thread(target=worker, args=(i,)) for i in range(vus)]
    for th in threads:
        th.start()
    for th in threads:
        th.join()


# ------------------------------------------------------------- workloads ----

def w1_api_mix(t, rec, levels, duration, warmup, pid, resources):
    users = register_users(t, max(levels), "mix")
    for vus in levels:
        t0 = time.perf_counter()
        cpu0 = None

        def iteration(i, measuring):
            nonlocal cpu0
            ck = users[i]["cookie"]
            steps = []
            st, ms, _, body = t.call("POST", "/api/v1/conversations", {"title": f"perf {i}"}, ck)
            steps.append(("POST /conversations", "POST", st, ms))
            cid = json.loads(body)["id"] if st == 201 else None
            st, ms, _, _ = t.call("GET", "/api/v1/conversations?page=0&size=10", cookie=ck)
            steps.append(("GET /conversations", "GET", st, ms))
            if cid:
                for ep, m, path in [("GET /conversations/{id}", "GET", f"/api/v1/conversations/{cid}"),
                                    ("GET /conversations/{id}/messages", "GET", f"/api/v1/conversations/{cid}/messages?limit=20"),
                                    ("DELETE /conversations/{id}", "DELETE", f"/api/v1/conversations/{cid}")]:
                    st, ms, _, _ = t.call(m, path, cookie=ck)
                    steps.append((ep, m, st, ms))
            if measuring():
                if cpu0 is None:
                    cpu0 = (time.perf_counter(), cpu_seconds(pid))
                for ep, m, st, ms in steps:
                    rec.add(workload="W1_api_mix", level=vus, variant="", endpoint=ep, method=m,
                            status=st, latency_ms=round(ms, 3), t_offset_s=round(time.perf_counter() - t0, 3))

        run_closed_loop(vus, duration, warmup, iteration)
        resources.append(_resource_row("W1_api_mix", vus, cpu0, pid))
        print(f"  W1 api_mix  vus={vus:<3} done")


def w2_login(t, rec, levels, duration, warmup, pid, resources):
    users = register_users(t, max(levels), "login")
    for vus in levels:
        t0 = time.perf_counter()
        cpu0 = None

        def iteration(i, measuring):
            nonlocal cpu0
            st, ms, _, _ = t.call("POST", "/api/v1/auth/login", {"email": users[i]["email"], "password": PASSWORD})
            if measuring():
                if cpu0 is None:
                    cpu0 = (time.perf_counter(), cpu_seconds(pid))
                rec.add(workload="W2_login", level=vus, variant="", endpoint="POST /auth/login", method="POST",
                        status=st, latency_ms=round(ms, 3), t_offset_s=round(time.perf_counter() - t0, 3))

        run_closed_loop(vus, duration, warmup, iteration)
        resources.append(_resource_row("W2_login", vus, cpu0, pid))
        print(f"  W2 login    vus={vus:<3} done")


def _resource_row(workload, level, cpu0, pid):
    if not pid or cpu0 is None:
        return {"workload": workload, "level": level, "server_cpu_cores": "", "server_rss_mb": ""}
    wall = time.perf_counter() - cpu0[0]
    used = cpu_seconds(pid) - cpu0[1]
    return {"workload": workload, "level": level,
            "server_cpu_cores": round(used / wall, 3), "server_rss_mb": round(rss_mb(pid), 1)}


def psql(container, user, db, sql):
    out = subprocess.run(["docker", "exec", "-i", container, "psql", "-U", user, "-d", db, "-v", "ON_ERROR_STOP=1",
                          "-qAt", "-c", sql], capture_output=True, text=True)
    if out.returncode != 0:
        raise SystemExit(f"psql failed: {out.stderr}")
    return out.stdout.strip()


def w3_pagination(t, rec, sizes, samples, pg):
    user = register_users(t, 1, "page")[0]
    base = datetime(2026, 1, 1, tzinfo=timezone.utc)
    convs = {}
    for n in sizes:
        st, _, _, body = t.call("POST", "/api/v1/conversations", {"title": f"seeded {n}"}, user["cookie"])
        cid = json.loads(body)["id"]
        psql(*pg, f"""
            INSERT INTO chat_messages (id, content, created_at, parent_message_id, sender_role, conversation_id)
            SELECT gen_random_uuid(), 'seeded message ' || g,
                   TIMESTAMPTZ '{base.isoformat()}' + g * INTERVAL '1 second', NULL,
                   CASE WHEN g % 2 = 0 THEN 'USER' ELSE 'ASSISTANT' END, '{cid}'
            FROM generate_series(1, {n}) AS g;""")
        middle = (base + timedelta(seconds=n // 2)).isoformat().replace("+00:00", "Z")
        convs[n] = (cid, middle)
    psql(*pg, "ANALYZE chat_messages;")
    total_rows = psql(*pg, "SELECT count(*) FROM chat_messages;")

    def measure(variant):
        for n in sizes:
            cid, middle = convs[n]
            for page, path in [("first page", f"/api/v1/conversations/{cid}/messages?limit=20"),
                               ("deep page (cursor at middle)", f"/api/v1/conversations/{cid}/messages?limit=20&cursor={middle}")]:
                for _ in range(10):  # warm-up
                    t.call("GET", path, cookie=user["cookie"])
                for _ in range(samples):
                    st, ms, _, _ = t.call("GET", path, cookie=user["cookie"])
                    rec.add(workload="W3_pagination", level=n, variant=f"{variant} | {page}",
                            endpoint="GET /conversations/{id}/messages?limit=20", method="GET",
                            status=st, latency_ms=round(ms, 3), t_offset_s=0)
            print(f"  W3 pagination {variant:<14} messages={n:<7} done")

    measure("with index")
    psql(*pg, "DROP INDEX IF EXISTS idx_messages_conversation_created;")
    try:
        measure("without index")
    finally:
        psql(*pg, "CREATE INDEX IF NOT EXISTS idx_messages_conversation_created "
                  "ON chat_messages (conversation_id, created_at);")
    return total_rows


def w4_rate_limit(t, rec, burst):
    user = register_users(t, 1, "burst")[0]
    ip = "127.250.250.250"
    barrier = threading.Barrier(burst)
    t0 = time.perf_counter()

    def one():
        barrier.wait()
        st, ms, hdrs, _ = t.call("GET", "/api/v1/conversations?page=0&size=10", cookie=user["cookie"], source_ip=ip)
        rec.add(workload="W4_rate_limit", level=burst, variant="single client IP", endpoint="GET /conversations",
                method="GET", status=st, latency_ms=round(ms, 3), t_offset_s=round(time.perf_counter() - t0, 3))

    threads = [threading.Thread(target=one) for _ in range(burst)]
    for th in threads:
        th.start()
    for th in threads:
        th.join()
    print(f"  W4 rate_limit burst={burst} done")


# --------------------------------------------------------------- summary ----

def summarize(rows):
    groups = {}
    for r in rows:
        groups.setdefault((r["workload"], r["level"], r["variant"], r["endpoint"]), []).append(r)
    out = []
    for (wl, lvl, var, ep), rs in sorted(groups.items(), key=lambda kv: (kv[0][0], int(kv[0][1]), kv[0][2], kv[0][3])):
        lat = [r["latency_ms"] for r in rs]
        span = (max(r["t_offset_s"] for r in rs) - min(r["t_offset_s"] for r in rs)) or None
        expected_429 = wl == "W4_rate_limit"
        errors = sum(1 for r in rs if r["status"] == 0 or (r["status"] >= 400 and not (expected_429 and r["status"] == 429)))
        out.append({
            "workload": wl, "level": lvl, "variant": var, "endpoint": ep, "requests": len(rs),
            "status_counts": json.dumps(dict(sorted(((str(s), sum(1 for r in rs if r["status"] == s))
                                                     for s in {r["status"] for r in rs})))),
            "error_rate_pct": round(100.0 * errors / len(rs), 2),
            "throughput_rps": round(len(rs) / span, 2) if span and wl in ("W1_api_mix", "W2_login") else "",
            "mean_ms": round(statistics.fmean(lat), 2), "p50_ms": round(pct(lat, 50), 2),
            "p90_ms": round(pct(lat, 90), 2), "p95_ms": round(pct(lat, 95), 2),
            "p99_ms": round(pct(lat, 99), 2), "max_ms": round(max(lat), 2),
        })
    return out


def write_csv(path, rows, fields=None):
    if not rows:
        return
    opener = (lambda: gzip.open(path, "wt", newline="")) if path.endswith(".gz") else (lambda: open(path, "w", newline=""))
    with opener() as f:
        w = csv.DictWriter(f, fieldnames=fields or list(rows[0].keys()))
        w.writeheader()
        w.writerows(rows)


def environment(args):
    def sh(cmd):
        try:
            return subprocess.run(cmd, capture_output=True, text=True, shell=True).stdout.strip()
        except Exception:
            return ""
    cpu = next((l.split(":", 1)[1].strip() for l in open("/proc/cpuinfo") if l.startswith("model name")), "")
    mem = next((int(l.split()[1]) // 1024 for l in open("/proc/meminfo") if l.startswith("MemTotal")), 0)
    return {
        "started_utc": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "git_commit": sh("git rev-parse --short HEAD"),
        "os": f"{platform.system()} {platform.release()}", "cpu": cpu, "logical_cores": os.cpu_count(),
        "memory_mb": mem, "python": platform.python_version(),
        "server_java": sh(f"/proc/{args.server_pid}/exe -version 2>&1 | head -1") if args.server_pid else "",
        "base_url": args.base_url, "docker_images": "pgvector/pgvector:pg16, redis:7-alpine",
        "levels_w1": args.w1_levels, "levels_w2": args.w2_levels, "duration_s": args.duration,
        "warmup_s": args.warmup, "pagination_sizes": args.page_sizes, "pagination_samples": args.page_samples,
        "burst": args.burst,
        "on_ac_power": sh("cat /sys/class/power_supply/A*/online 2>/dev/null | head -1"),
        "avg_cpu_mhz_at_start": sh("awk '/MHz/{s+=$4;n++} END{if(n) print int(s/n)}' /proc/cpuinfo"),
        "note": "Load generator, application and containers share one machine (see Threats to validity).",
    }


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--base-url", default="http://127.0.0.1:8090")
    ap.add_argument("--server-pid", type=int, default=None, help="java PID, for server CPU / RSS sampling")
    ap.add_argument("--pg-container", default="perf-pg")
    ap.add_argument("--pg-user", default="perf")
    ap.add_argument("--pg-db", default="raghub")
    ap.add_argument("--out", default="deliverbals/evidence/performance")
    ap.add_argument("--w1-levels", default="1,5,10,25,50")
    ap.add_argument("--w2-levels", default="1,5,10,25")
    ap.add_argument("--duration", type=int, default=30)
    ap.add_argument("--warmup", type=int, default=5)
    ap.add_argument("--page-sizes", default="100,1000,10000,100000")
    ap.add_argument("--page-samples", type=int, default=200)
    ap.add_argument("--burst", type=int, default=50)
    args = ap.parse_args()

    os.makedirs(args.out, exist_ok=True)
    t = Target(args.base_url)
    rec = Recorder()
    resources = []
    env = environment(args)
    w1 = [int(x) for x in args.w1_levels.split(",")]
    w2 = [int(x) for x in args.w2_levels.split(",")]
    sizes = [int(x) for x in args.page_sizes.split(",")]

    print("W1 api_mix"); w1_api_mix(t, rec, w1, args.duration, args.warmup, args.server_pid, resources)
    print("W2 login"); w2_login(t, rec, w2, args.duration, args.warmup, args.server_pid, resources)
    print("W3 pagination"); env["chat_messages_rows_after_seed"] = w3_pagination(
        t, rec, sizes, args.page_samples, (args.pg_container, args.pg_user, args.pg_db))
    print("W4 rate_limit"); w4_rate_limit(t, rec, args.burst)

    env["finished_utc"] = datetime.now(timezone.utc).isoformat(timespec="seconds")
    write_csv(os.path.join(args.out, "raw_requests.csv.gz"), rec.rows, Recorder.FIELDS)
    write_csv(os.path.join(args.out, "summary.csv"), summarize(rec.rows))
    write_csv(os.path.join(args.out, "server_resources.csv"), resources)
    with open(os.path.join(args.out, "environment.json"), "w") as f:
        json.dump(env, f, indent=2)
    print(f"wrote {len(rec.rows)} samples to {args.out}")


if __name__ == "__main__":
    main()
