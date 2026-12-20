# Performance Testing — STATUS: PENDING

> **Integrity Notice:** No load, stress, or latency benchmarks have been executed yet against RAG Hub. No measurements, charts, or throughput numbers have been fabricated.

## Required Work to Complete This Section

1. **Workload Scripts & Configuration:** Create executable **k6** or **Apache JMeter** scripts targeting a Docker Compose stack (`docker compose up -d`):
   - **Workload 1 (Read/Write API Mix):** Login + `GET /api/v1/conversations` + `GET /api/v1/conversations/{id}/messages?limit=20` across 1, 10, and 25 concurrent virtual users.
   - **Workload 2 (Cursor Pagination Scaling):** Measure p50/p95/p99 latency on conversations seeded with 100, 1,000, and 10,000 messages to verify `idx_messages_conversation_created`.
   - **Workload 3 (Rate Limiting):** Burst >10 req/min per IP (Bucket4j `429`) and >5 prompts/60s (Resilience4j `429`) to confirm enforcement under load.
   - **Workload 4 (Document Ingestion):** Concurrent `.txt`/`.pdf`/`.docx` uploads (1–5 files, up to 10 MB) measuring Tika + chunking latency.
2. **Raw Measurements:** Archive raw JSON/CSV exports (p50, p95, p99 latency, throughput req/s, error rate %).
3. **Comparison Charts:** Generate baseline vs high-concurrency latency/throughput charts.
4. **Interpretation:** Analyze measured bottlenecks (DB pool, Redis latency, virtual threads) and document findings directly in this document.
