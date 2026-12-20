"""
Black-box State Transition Testing for Conversations, RAG SSE Streaming,
Semantic Caching, and Message Deletion Lifecycles.
"""

from __future__ import annotations

import json

import pytest

from conftest import make_txt_bytes, unique_user_payload

pytestmark = pytest.mark.state_transition


def test_conversation_crud_and_cross_user_isolation(registered_user, make_client):
    """Non-LLM state transitions: Create -> List -> Get -> Isolation -> Delete -> 404."""
    client_a, _, _ = registered_user

    # 1. Create conversation
    r_create = client_a.post("/api/v1/conversations", json={"title": "Black-Box Session"})
    assert r_create.status_code == 201
    conv_id = r_create.json()["id"]

    # 2. Retrieve in list and single GET
    r_list = client_a.get("/api/v1/conversations")
    assert r_list.status_code == 200
    assert any(c["id"] == conv_id for c in r_list.json()["conversations"])
    assert client_a.get(f"/api/v1/conversations/{conv_id}").status_code == 200

    # 3. Cross-user isolation: User B cannot view, read messages of, or delete User A's conversation
    client_b = make_client()
    assert client_b.post("/api/v1/auth/register", json=unique_user_payload()).status_code == 201
    try:
        assert client_b.get(f"/api/v1/conversations/{conv_id}").status_code == 404
        assert client_b.get(f"/api/v1/conversations/{conv_id}/messages").status_code == 404
        assert client_b.delete(f"/api/v1/conversations/{conv_id}").status_code == 404
    finally:
        client_b.delete("/api/v1/users/me")

    # 4. Delete conversation -> subsequent GET returns 404
    assert client_a.delete(f"/api/v1/conversations/{conv_id}").status_code == 204
    assert client_a.get(f"/api/v1/conversations/{conv_id}").status_code == 404
    assert client_a.delete("/api/v1/conversations/cache").status_code == 204


@pytest.mark.rag
def test_rag_chat_sse_cache_and_message_deletion_state_transitions(registered_user, make_client):
    """
    Full RAG State Machine:
      NoDocs -> Chat rejected (404)
      DocsIngested -> First Chat streams SSE (sources + delta)
      RepeatedChat -> Cache hit streams SSE + persists USER & ASSISTANT messages
      Cross-user isolation on POST/DELETE message -> 404
      Delete ASSISTANT msg -> 403 Forbidden
      Delete USER msg -> 204 (cascades to paired ASSISTANT msg)
      Clear Cache -> 204
      Delete Conversation -> 204 (subsequent chat -> 404)
    """
    client, _, _ = registered_user

    # 1. Create conversation with no documents uploaded -> chat fails with 404
    conv = client.post("/api/v1/conversations", json={"title": "RAG Flow"}).json()
    conv_id = conv["id"]

    sse_no_docs = client.stream_chat(conv_id, "What is in my knowledge base?")
    assert sse_no_docs.status_code == 404

    # 2. Upload document -> transition to DocsIngested
    r_up = client.post(
        "/api/v1/documents",
        files=[("file", ("rag_guide.txt", make_txt_bytes(), "text/plain"))],
    )
    assert r_up.status_code == 201

    # 3. First query -> SSE stream with `sources` and `delta`
    prompt = "What does RAG Hub combine to produce grounded answers?"
    sse_first = client.stream_chat(conv_id, prompt)
    assert sse_first.status_code == 200
    sources_events = [e for e in sse_first.events if e.event == "sources"]
    delta_events = [e for e in sse_first.events if e.event == "delta"]
    assert len(sources_events) == 1
    assert "rag_guide.txt" in json.loads(sources_events[0].data)
    assert len(delta_events) >= 1

    # 4. Repeat query -> Cache hit also returns `sources` and `delta`
    sse_cached = client.stream_chat(conv_id, prompt)
    assert sse_cached.status_code == 200
    assert any(e.event == "sources" for e in sse_cached.events)
    assert any(e.event == "delta" for e in sse_cached.events)

    # 5. Inspect persisted messages (2 pairs = 4 messages)
    r_msgs = client.get(f"/api/v1/conversations/{conv_id}/messages", params={"limit": 10})
    assert r_msgs.status_code == 200
    messages = r_msgs.json()["messages"]
    assert len(messages) >= 2

    assistant_msg = next(m for m in messages if m["role"] == "ASSISTANT")
    user_msg = next(m for m in messages if m["role"] == "USER")

    # 5b. Cross-user isolation on chat & message deletion
    client_b = make_client()
    assert client_b.post("/api/v1/auth/register", json=unique_user_payload()).status_code == 201
    try:
        assert client_b.stream_chat(conv_id, "Can User B hijack User A conversation?").status_code == 404
        assert client_b.delete(f"/api/v1/conversations/{conv_id}/messages/{user_msg['id']}").status_code == 404
    finally:
        client_b.delete("/api/v1/users/me")

    # 6. Deleting an ASSISTANT message directly is forbidden (403)
    assert client.delete(f"/api/v1/conversations/{conv_id}/messages/{assistant_msg['id']}").status_code == 403

    # 7. Deleting a USER message cascades to its ASSISTANT reply (204)
    before_count = len(messages)
    assert client.delete(f"/api/v1/conversations/{conv_id}/messages/{user_msg['id']}").status_code == 204
    after_msgs = client.get(f"/api/v1/conversations/{conv_id}/messages", params={"limit": 10}).json()["messages"]
    assert len(after_msgs) == before_count - 2

    # 8. Clear cache & delete conversation -> chat to deleted conversation returns 404
    assert client.delete("/api/v1/conversations/cache").status_code == 204
    assert client.delete(f"/api/v1/conversations/{conv_id}").status_code == 204
    assert client.get(f"/api/v1/conversations/{conv_id}").status_code == 404
    assert client.stream_chat(conv_id, "Message after deletion").status_code == 404
