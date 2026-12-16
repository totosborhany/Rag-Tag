"""
Black-box Boundary Value Analysis (BVA) tests for IP Rate Limiting
(IpRateLimitingFilter: 10 requests per 60 seconds per client IP).
"""

from __future__ import annotations

import uuid

import pytest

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
