"""
Black-box Equivalence Partitioning (EP) & Boundary Value Analysis (BVA) tests
for Conversation & Chat endpoints (/api/v1/conversations/**).
"""

from __future__ import annotations

import uuid

import pytest

from conftest import make_txt_bytes

pytestmark = pytest.mark.ep_bva


# ---------------------------------------------------------------------------
# POST /api/v1/conversations — EP
# ---------------------------------------------------------------------------

@pytest.mark.parametrize(
    "title,expected_status",
    [
        ("Project Architecture Q&A", 201),
        ("A", 201),
        ("", 400),
        ("   ", 400),
        (None, 400),
    ],
)
def test_create_conversation_title_ep_bva(registered_user, title, expected_status):
    client, _, _ = registered_user
    resp = client.post("/api/v1/conversations", json={"title": title})
    assert resp.status_code == expected_status
    if expected_status == 201:
        body = resp.json()
        assert body["title"] == title
        assert "id" in body


# ---------------------------------------------------------------------------
# GET /api/v1/conversations & /{id} — Pagination & Path BVA
# ---------------------------------------------------------------------------

def test_list_conversations_pagination_and_missing_id(registered_user):
    client, _, _ = registered_user
    r_list = client.get("/api/v1/conversations", params={"page": 0, "size": 5})
    assert r_list.status_code == 200
    body = r_list.json()
    assert body["pageSize"] == 5
    assert isinstance(body["conversations"], list)

    assert client.get(f"/api/v1/conversations/{uuid.uuid4()}").status_code == 404
    assert client.get("/api/v1/conversations/not-a-uuid").status_code == 404


# ---------------------------------------------------------------------------
# POST /api/v1/conversations/{id}/messages — ChatRequest Length BVA
# ---------------------------------------------------------------------------

@pytest.mark.parametrize(
    "case_id,message",
    [
        ("EP_empty", ""),
        ("EP_whitespace", "   \t\n  "),
        ("BVA_len_501_exceeds_max", "x" * 501),
    ],
)
def test_chat_message_invalid_length_returns_400(registered_user, case_id, message):
    """BVA: ChatRequest enforces @NotBlank and @Size(max = 500)."""
    client, _, _ = registered_user
    conv = client.post("/api/v1/conversations", json={"title": "BVA Chat"}).json()

    sse = client.stream_chat(conv["id"], message)
    assert sse.status_code == 400, f"[{case_id}] {sse.status_code}: {sse.raw_body}"


@pytest.mark.rag
@pytest.mark.parametrize(
    "case_id,message",
    [
        ("BVA_len_1_min", "?"),
        ("BVA_len_500_max", "Explain RAG Hub retrieval. " * 18 + "Explain RAG Hub!"),  # <= 500 chars
    ],
)
def test_chat_message_valid_length_boundaries_stream_sse(registered_user, case_id, message):
    """BVA: Valid message lengths (1 char and <=500 chars) stream SSE events."""
    assert 1 <= len(message) <= 500
    client, _, _ = registered_user

    up = client.post(
        "/api/v1/documents",
        files=[("file", ("knowledge.txt", make_txt_bytes(), "text/plain"))],
    )
    assert up.status_code == 201

    conv = client.post("/api/v1/conversations", json={"title": f"Chat {case_id}"}).json()
    sse = client.stream_chat(conv["id"], message)
    assert sse.status_code == 200, f"[{case_id}] {sse.status_code}: {sse.raw_body}"
    event_names = [e.event for e in sse.events]
    assert "sources" in event_names


# ---------------------------------------------------------------------------
# GET /api/v1/conversations/{id}/messages — Cursor Pagination BVA
# ---------------------------------------------------------------------------

def test_get_conversation_messages_empty_cursor_bva(registered_user):
    client, _, _ = registered_user
    conv = client.post("/api/v1/conversations", json={"title": "Empty History"}).json()

    resp = client.get(f"/api/v1/conversations/{conv['id']}/messages", params={"limit": 1})
    assert resp.status_code == 200
    body = resp.json()
    assert body["messages"] == []
    assert body["hasNext"] is False
    assert body["nextCursor"] is None
