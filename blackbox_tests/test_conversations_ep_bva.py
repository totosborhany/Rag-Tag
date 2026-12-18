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


def test_list_conversations_multipage_pagination_bva(registered_user):
    """BVA: Create 3 conversations and paginate with size=2 across pages 0, 1, 2."""
    client, _, _ = registered_user
    for i in range(3):
        assert client.post("/api/v1/conversations", json={"title": f"Conv {i}"}).status_code == 201

    p0 = client.get("/api/v1/conversations", params={"page": 0, "size": 2})
    assert p0.status_code == 200
    b0 = p0.json()
    assert b0["totalItems"] == 3
    assert b0["totalPages"] == 2
    assert len(b0["conversations"]) == 2

    p1 = client.get("/api/v1/conversations", params={"page": 1, "size": 2}).json()
    assert len(p1["conversations"]) == 1

    p2 = client.get("/api/v1/conversations", params={"page": 2, "size": 2}).json()
    assert p2["conversations"] == []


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
        ("BVA_len_500_max", ("Explain RAG Hub retrieval. " * 20)[:500]),
    ],
)
def test_chat_message_valid_length_boundaries_stream_sse(registered_user, case_id, message):
    """BVA: Valid message lengths (1 char and exact 500 chars) stream SSE events."""
    assert 1 <= len(message) <= 500
    if case_id == "BVA_len_500_max":
        assert len(message) == 500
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


@pytest.mark.parametrize("bad_limit", [0, -1])
def test_get_conversation_messages_invalid_limit_returns_400(registered_user, bad_limit):
    """BVA: Non-positive `limit` (0, -1) should return 400 rather than 500."""
    client, _, _ = registered_user
    conv = client.post("/api/v1/conversations", json={"title": "Limit BVA"}).json()
    resp = client.get(f"/api/v1/conversations/{conv['id']}/messages", params={"limit": bad_limit})
    assert resp.status_code == 400


@pytest.mark.rag
def test_get_conversation_messages_multipage_cursor_pagination_bva(registered_user):
    """BVA + State: Traverse 4 persisted messages (2 Q&A turns) with limit=2 via nextCursor."""
    client, _, _ = registered_user
    assert client.post(
        "/api/v1/documents",
        files=[("file", ("cursor_doc.txt", make_txt_bytes(), "text/plain"))],
    ).status_code == 201

    conv = client.post("/api/v1/conversations", json={"title": "Cursor Pagination"}).json()
    conv_id = conv["id"]

    assert client.stream_chat(conv_id, "First question about RAG Hub?").status_code == 200
    assert client.stream_chat(conv_id, "Second question about vector search?").status_code == 200

    page1 = client.get(f"/api/v1/conversations/{conv_id}/messages", params={"limit": 2})
    assert page1.status_code == 200
    b1 = page1.json()
    assert len(b1["messages"]) == 2
    assert b1["hasNext"] is True
    assert b1["nextCursor"] is not None

    page2 = client.get(
        f"/api/v1/conversations/{conv_id}/messages",
        params={"limit": 2, "cursor": b1["nextCursor"]},
    )
    assert page2.status_code == 200
    b2 = page2.json()
    assert len(b2["messages"]) == 2
    assert b2["hasNext"] is False
    assert b2["nextCursor"] is None

    ids_page1 = {m["id"] for m in b1["messages"]}
    ids_page2 = {m["id"] for m in b2["messages"]}
    assert ids_page1.isdisjoint(ids_page2)


@pytest.mark.rag
def test_chat_to_missing_conversation_returns_404(registered_user):
    """EP: Valid ChatRequest to a non-existent conversation UUID returns 404."""
    client, _, _ = registered_user
    sse = client.stream_chat(str(uuid.uuid4()), "Does this conversation exist?")
    assert sse.status_code == 404
