# Performance Testing — Workloads, Raw Measurements, Comparison Charts & Interpretation

> All numbers below come from our own execution on 2026-12-20 (10:45–10:51 UTC, commit `2f86125`).
> Raw data, the per-level summary and the host description are in [evidence/performance/](evidence/performance/).

---

## 1. Objective & Scope

| Question | Workload |
|---|---|
| How do throughput and latency of the authenticated API change as concurrency grows? | **W1** conversation CRUD mix, 1 / 5 / 10 / 25 / 50 virtual users (VUs) |
| What does the deliberately expensive BCrypt login cost, and where does it saturate? | **W2** login, 1 / 5 / 10 / 25 VUs |
| Does cursor pagination (Req 17) stay fast as a conversation grows, and how much is due to `idx_messages_conversation_created`? | **W3** pagination on 100 / 1k / 10k / 100k-message conversations, **with vs. without the index** |
| Does the per-IP limit (Req 24, 10 req/min) hold under a concurrent burst? | **W4** 50 simultaneous requests from one client IP |

**Out of scope:** the RAG chat (`POST /conversations/{id}/messages`) and document upload paths. Both call the external
Gemini API (LLM and embeddings), so their latency would mostly measure a third-party service and our API quota, not the SUT.
No API key is used and no request leaves the machine.

---

## 2. Workload Script & Configuration

| File | Purpose |
|---|---|
| [../performance/loadtest.py](../performance/loadtest.py) | Workload driver (Python standard library only). Runs W1–W4 and writes raw + summary data |
| [../performance/application-perf.properties](../performance/application-perf.properties) | Server configuration for the run (production-equivalent limits, dummy secrets, port 8090) |
| [../performance/make_charts.py](../performance/make_charts.py) | Builds the comparison charts from the raw data (`matplotlib`) |
| [../performance/generator_check.py](../performance/generator_check.py) | Diagnostic used in §5.1 to locate the W1 plateau |

**Reproduce:**
```bash
docker run -d --name perf-pg -e POSTGRES_DB=raghub -e POSTGRES_USER=perf -e POSTGRES_PASSWORD=perfpass -p 5433:5432 pgvector/pgvector:pg16
docker run -d --name perf-redis -p 6380:6379 redis:7-alpine
./gradlew bootJar -x test
java -Xmx1g -jar build/libs/rag-hub-0.0.1-SNAPSHOT.jar \
     --spring.config.additional-location=file:performance/application-perf.properties &
python3 performance/loadtest.py --server-pid $! --out deliverbals/evidence/performance
python3 performance/make_charts.py --data deliverbals/evidence/performance   # needs: pip install -r performance/requirements.txt
```

**Workload parameters:** W1/W2 are closed-loop (each VU sends its next request as soon as the previous one returns),
with a **5 s warm-up (discarded) and 30 s measured** per level. W1 iteration = `POST /conversations` → `GET /conversations`
→ `GET /conversations/{id}` → `GET /conversations/{id}/messages?limit=20` → `DELETE /conversations/{id}`, one user account per VU.
W3 sends 10 warm-up + **200 measured** sequential requests per cell. For a W3 conversation of *n* messages, the history is
seeded directly in PostgreSQL (`generate_series`, one message per second), because messages can only be created through the
LLM endpoint. The index is dropped for the "without" variant and re-created afterwards.

**Simulated clients:** `IpRateLimitingFilter` limits each client IP (`request.getRemoteAddr()`) to 10 requests per minute.
To measure capacity *without disabling that filter*, W1–W3 bind each request to its own loopback source address
(`127.x.y.z`), so every request is a distinct simulated client. The limiter still runs on every request, including its
Redis bucket lookup, so its cost is included in all latencies. It just never has to block. W4 uses one fixed address to
test enforcement. The black-box suite uses the same technique ([conftest.py](../blackbox_tests/conftest.py)).

### Environment ([environment.json](evidence/performance/environment.json))
| Item | Value |
|---|---|
| Host | 12th Gen Intel Core i5-12450H (12 logical cores), 15.6 GB RAM, Linux 7.3.9 (laptop) |
| SUT | RAG Hub `0.0.1-SNAPSHOT` @ `2f86125`, OpenJDK 21.0.13, `-Xmx1g`, virtual threads on, HikariCP default pool (10) |
| Data stores | `pgvector/pgvector:pg16`, `redis:7-alpine` (Docker, same host) |
| Load generator | Python 3.14, `http.client` + threads, same host |

---

## 3. Raw Measurements

| File | Content |
|---|---|
| [raw_requests.csv.gz](evidence/performance/raw_requests.csv.gz) | **227,039** individual requests: workload, level, variant, endpoint, HTTP status, latency (ms), time offset |
| [summary.csv](evidence/performance/summary.csv) | Per workload / level / endpoint: count, status mix, error %, throughput, mean, p50/p90/p95/p99/max |
| [server_resources.csv](evidence/performance/server_resources.csv) | Server process CPU (cores used, from `/proc/<pid>/stat`) and RSS per W1/W2 level |
| [diagnostic_generator_ceiling.txt](evidence/performance/diagnostic_generator_ceiling.txt) | §5.1 plateau diagnostic (one vs. two load-generator processes) |

**Error rate: 0 % in every workload and level.** In W4 the 40 × `429` responses are the expected outcome, not errors.

### W1 — Conversation CRUD mix (all five endpoints combined)
| VUs | Requests | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) | Errors | Server CPU (cores) |
|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 6,385 | 212.9 | 2.80 | 9.69 | 11.11 | 0 | 0.83 |
| 5 | 27,835 | 928.1 | 2.51 | 13.13 | 14.99 | 0 | 1.24 |
| 10 | 45,585 | 1,519.2 | 4.18 | 15.35 | 17.49 | 0 | 1.82 |
| 25 | 63,915 | 2,127.7 | 10.86 | 20.78 | 23.80 | 0 | 2.63 |
| 50 | 67,630 | 2,249.8 | 21.60 | 34.18 | 41.57 | 0 | 2.88 |

Per endpoint at 1 VU (p50): reads `GET /conversations` 2.35 ms, `GET /{id}` 1.83 ms, `GET /{id}/messages` 1.75 ms; writes
`POST` 8.09 ms, `DELETE` 8.37 ms. Full per-endpoint data is in [summary.csv](evidence/performance/summary.csv).

### W2 — Login (BCrypt, cost factor 10)
| VUs | Requests | Throughput (logins/s) | p50 (ms) | p95 (ms) | p99 (ms) | Errors | Server CPU (cores) |
|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 531 | 17.7 | 56.39 | 57.61 | 59.19 | 0 | 0.99 |
| 5 | 2,501 | 83.3 | 58.97 | 65.02 | 65.49 | 0 | 4.96 |
| 10 | 4,713 | 156.8 | 63.91 | 68.03 | 73.91 | 0 | 9.81 |
| 25 | 4,694 | 155.7 | 159.76 | 179.58 | 189.09 | 0 | 9.86 |

### W3 — Cursor pagination, `limit=20`, median latency (ms), 200 samples per cell
`chat_messages` held **111,100 rows** in total (all four seeded conversations).

| Messages in conversation | With index: first page | With index: deep page | Without index: first page | Without index: deep page |
|---:|---:|---:|---:|---:|
| 100 | 1.60 | 1.64 | 6.92 | 7.26 |
| 1,000 | 0.77 | 0.97 | 6.96 | 7.16 |
| 10,000 | 0.87 | 0.96 | 8.36 | 7.72 |
| 100,000 | **0.70** | **0.75** | **21.92** | **14.97** |

"Deep page" uses a cursor at the middle of the conversation. p95 values are in [summary.csv](evidence/performance/summary.csv).

### W4 — 50 concurrent requests from one client IP
| Outcome | Count | Median latency (ms) | Min–max (ms) |
|---|---:|---:|---:|
| `200 OK` | **10** | 9.07 | 6.08–13.23 |
| `429 Too Many Requests` | **40** | 22.58 | 17.26–25.04 |

---

## 4. Comparison Charts

![Throughput and latency vs concurrency for W1 and W2](evidence/performance/chart_concurrency.png)

![Pagination latency with vs without idx_messages_conversation_created](evidence/performance/chart_pagination_index.png)

---

## 5. Interpretation

### 5.1 W1 — the API scales almost linearly to 10 VUs; the 50-VU plateau is the load generator, not the server
- Throughput grows **7.1×** from 1 to 10 VUs (213 → 1,519 req/s) while p95 stays under 16 ms. Each extra VU is mostly
  added capacity, not queueing.
- From 25 to 50 VUs, throughput rises only 6 % (2,128 → 2,250 req/s) while p50 doubles (10.9 → 21.6 ms). Little's law
  matches the measurement: 50 VUs / 2,250 req/s ≈ 22 ms of time in the system per request. So the extra VUs are waiting,
  not working.
- **Where they wait:** the server used only **2.9 of 12 cores** at 50 VUs, but the single-process Python load generator used
  **0.91 cores**, i.e. it was pinned at one core by the GIL. A back-to-back diagnostic (same conditions) compared one generator
  process with 50 VUs against two processes with 25 VUs each. Two processes delivered **+75 % throughput (≈1,957 vs. ≈1,116 req/s)
  and lower latency (p50 ≈25 vs. ≈43 ms)**
  ([diagnostic](evidence/performance/diagnostic_generator_ceiling.txt)). So the plateau is a **measurement ceiling**:
  the server had headroom we could not drive from one Python process.
- **Writes cost ~4× reads** (p50 ≈8 ms vs ≈2 ms at 1 VU). `POST` and `DELETE` commit a transaction, and `DELETE` also
  schedules the after-commit Redis and PgVector cleanup (Req 16). Reads are a single indexed lookup.

### 5.2 W2 — login is CPU-bound by design and saturates at the core count
- One login costs ≈56 ms, almost all of it BCrypt (cost 10). Throughput scales linearly (17.7 → 83.3 → 156.8 logins/s),
  and server CPU tracks the VU count almost exactly (≈1 core per concurrent login, **9.8 cores at 10 VUs**).
- At 25 VUs the CPU is saturated: throughput stays flat (156 logins/s) and latency grows 2.5× to ≈160 ms. Again Little's
  law matches: 25 / 155.7 req/s = 161 ms. This is pure CPU queueing.
- **This is the intended trade-off, not a defect.** The same per-hash cost is what makes offline password cracking
  expensive. Together with the 10 req/min per-IP limit, it also bounds online guessing. On this host, capacity is about
  **150 logins/s**. If more is needed, add instances (the API is stateless: JWTs plus Redis), rather than lowering the cost factor.

### 5.3 W3 — keyset pagination is O(page size) thanks to `idx_messages_conversation_created`
- **With the index**, latency is flat at ≈0.7–1.6 ms from 100 to 100,000 messages, for the first page and for a page
  deep in the history alike. The cursor (`created_at < :before ORDER BY created_at DESC LIMIT 21`) lets PostgreSQL read
  exactly 21 rows. `EXPLAIN ANALYZE` on the 100k conversation shows `Index Scan Backward using idx_messages_conversation_created … rows=21`.
- **Without the index**, every request runs `Seq Scan on chat_messages` over all 111,100 rows (`Rows Removed by Filter: 11100`)
  followed by a top-N sort. That sets a ≈7 ms floor even for a 100-message conversation, and the cost grows with the
  matching rows: **31× slower at 100k messages for the first page (21.9 vs 0.70 ms), 20× for a deep page**. The deep page
  is cheaper than the first page here only because the cursor halves the rows to sort.
- **Conclusion:** the composite index is essential to Req 17. Removing it, or changing the query to `OFFSET` paging,
  would make latency grow with the table instead of the page size.

### 5.4 W4 — rate limiting is exact under concurrency
- Of 50 truly concurrent requests from one IP, **exactly 10 were admitted and 40 rejected with `429`**. There was no
  over-admission despite the race, because Bucket4j's Redis-backed bucket uses atomic compare-and-swap.
- The rejected requests took longer (median 22.6 ms vs 9.1 ms for admitted ones). Our explanation, not separately measured: 50 clients
  contend for the same Redis key, so the later ones go through several CAS retries before being told "no tokens".
  Even so, a rejection costs about as much as a normal request at moderate load, so the limiter is cheap protection.
- Bucket keys (`rate_limit:ip:<addr>`) carry a TTL of up to 1 hour (`ExpirationAfterWriteStrategy`), so the 263k keys
  created by the simulated clients expire by themselves. There is no unbounded Redis growth.

---

## 6. Threats to Validity
1. **Single host:** the load generator, SUT, PostgreSQL and Redis share one laptop, so they compete for CPU. Absolute
   numbers are lower than on dedicated hardware, especially W2 (CPU-bound).
2. **Host power state:** this was not controlled. A later diagnostic on battery (≈1.2 GHz average clock) gave roughly
   half the main run's W1 throughput. Comparisons *within* a workload were measured back to back and stay valid;
   absolute numbers should be quoted with the host state. `loadtest.py` now records AC power and clock speed in
   `environment.json` for future runs.
3. **Load-generator ceiling:** one Python process tops out at ≈1 core (§5.1). W1 above 25 VUs therefore under-reports
   server capacity. A multi-process or distributed generator (e.g. k6) is needed to find the server's true limit.
4. **New connection per request:** required to give each request its own source IP. It adds TCP connect time
   (loopback, sub-millisecond) that keep-alive clients would not pay.
5. **Short runs:** 30 s per level shows steady-state behaviour, not memory growth or GC over hours. No soak test was run.
6. **Synthetic data:** W3 messages are generated rows (short text, 1 s apart), and LLM-dependent paths are excluded (§1).

## 7. Recommendations
- **Keep `idx_messages_conversation_created`** and the keyset (cursor) design. It is worth 20–31× at 100k messages.
- **Size login capacity by CPU:** ≈1 core per concurrent login at cost 10. Scale horizontally rather than weakening BCrypt.
- **Re-run W1 with a multi-process generator** on a separate machine to find the server's real throughput ceiling, and
  add LLM-path workloads against a mocked Gemini endpoint (as in the integration tests) to measure SSE overhead without quota cost.
