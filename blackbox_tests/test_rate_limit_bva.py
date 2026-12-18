"""
Black-box Boundary Value Analysis (BVA) tests for IP Rate Limiting
(IpRateLimitingFilter: 10 requests per 60 seconds per client IP).
"""

from __future__ import annotations

import uuid

import pytest

from conftest import make_txt_bytes, next_test_ip

pytestmark = [pytest.mark.ep_bva, pytest.mark.rate_limit]


def test_ip_rate_limit_boundary_10_allowed_11th_returns_429(make_client):
    """
    BVA on Bucket4j IP bucket (capacity=10, refill=10/min):
    - Requests 1..10 from the same IP succeed (X-Rate-Limit-Remaining: 9..0).
    - Request 11 (boundary + 1) returns 429 Too Many Requests.
    """
    pinned_ip = f"198.51.100.{uuid.uuid4().int % 200 + 10}"
    client = make_client(forwarded_ip=pinned_ip)

    for attempt in range(1, 11):
        resp = client.get("/actuator/health")
        assert resp.status_code == 200, f"Request #{attempt} unexpectedly failed: {resp.status_code}"
        remaining = resp.headers.get("X-Rate-Limit-Remaining")
        assert remaining == str(10 - attempt), f"Expected remaining={10 - attempt}, got {remaining}"

    # 11th request exceeds capacity -> 429
    blocked = client.get("/actuator/health")
    assert blocked.status_code == 429
    assert "X-Rate-Limit-Retry-After-Seconds" in blocked.headers


@pytest.mark.rag
def test_rag_llm_rate_limiter_boundary_5_allowed_6th_returns_429(registered_user):
    """
    BVA on Resilience4j `ragLlmLimiter` (limitForPeriod=5, limitRefreshPeriod=60s):
    - Rotate X-Forwarded-For per call so IpRateLimitingFilter (10/min) does not interfere.
    - Chat requests 1..5 succeed (200 SSE).
    - Chat request 6 (boundary + 1) triggers 429 Too Many Requests.
    """
    client, _, _ = registered_user
    assert client.post(
        "/api/v1/documents",
        files=[("file", ("limiter_doc.txt", make_txt_bytes(), "text/plain"))],
    ).status_code == 201

    conv = client.post("/api/v1/conversations", json={"title": "LLM Rate Limit"}).json()
    conv_id = conv["id"]

    for idx in range(1, 6):
        client.forwarded_ip = next_test_ip()
        sse = client.stream_chat(conv_id, f"Rate limit query #{idx}: summarize RAG Hub.")
        assert sse.status_code == 200, f"LLM call #{idx} unexpectedly failed: {sse.status_code} {sse.raw_body}"

    client.forwarded_ip = next_test_ip()
    blocked = client.stream_chat(conv_id, "Rate limit query #6: should be rate limited.")
    assert blocked.status_code == 429
