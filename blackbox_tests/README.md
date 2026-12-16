# RAG Hub — Black-Box `pytest` Suite

External HTTP/SSE black-box test suite covering **Equivalence Partitioning (EP)**, **Boundary Value Analysis (BVA)**, and **State Transition Testing**.

## 1. Setup

```bash
python3 -m venv blackbox_tests/.venv
blackbox_tests/.venv/bin/pip install -r blackbox_tests/requirements.txt
```

## 2. Running Tests

Start PostgreSQL (`pgvector`), Redis, and the Spring Boot application (`http://localhost:8080`, or override via `RAG_HUB_BASE_URL`).

- **Offline / No Gemini Key (`-m "not rag"`):**
  ```bash
  blackbox_tests/.venv/bin/pytest blackbox_tests -m "not rag"
  ```
- **Full Suite (with live `GEMINI_API_KEY` for ingestion & SSE chat):**
  ```bash
  RAG_HUB_BASE_URL=http://localhost:8080 blackbox_tests/.venv/bin/pytest blackbox_tests
  ```
- **Run by Technique:**
  ```bash
  blackbox_tests/.venv/bin/pytest blackbox_tests -m ep_bva
  blackbox_tests/.venv/bin/pytest blackbox_tests -m state_transition
  ```

After any run, open `blackbox_tests/reports/report.html` in a browser for the self-contained HTML test report.

## 3. Exporting the Test Specification to PDF

To regenerate `blackbox_tests/TEST_SPECIFICATION.pdf` from `blackbox_tests/TEST_SPECIFICATION.md` (with rendered vector state diagrams):

```bash
python3 blackbox_tests/export_pdf.py
```
