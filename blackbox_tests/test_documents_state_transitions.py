"""
Black-box State Transition Testing for Document Lifecycle & Multi-User Isolation.

State Machine Verified:
  EmptyLibrary
    --[POST /documents (201)]--> Ingested (COMPLETED, retrievable in list & by ID)
    --[Cross-user GET/DELETE by User B]--> IsolationEnforced (404)
    --[DELETE /documents/{id} (204)]--> Deleted (GET -> 404, list count decremented)
"""

from __future__ import annotations

import pytest

from conftest import make_txt_bytes, unique_user_payload

pytestmark = [pytest.mark.state_transition, pytest.mark.rag]


def test_document_lifecycle_and_tenant_isolation(registered_user, make_client):
    client_a, _, _ = registered_user

    # 1. State: EmptyLibrary
    r_empty = client_a.get("/api/v1/documents")
    assert r_empty.status_code == 200
    assert r_empty.json()["totalItems"] == 0

    # 2. Transition: EmptyLibrary -> Ingested
    r_up = client_a.post(
        "/api/v1/documents",
        files=[("file", ("architecture.txt", make_txt_bytes(), "text/plain"))],
    )
    assert r_up.status_code == 201, f"{r_up.status_code}: {r_up.text}"
    uploaded_docs = r_up.json()["Documents : "]
    assert len(uploaded_docs) == 1
    doc_id = uploaded_docs[0]["id"]
    assert uploaded_docs[0]["status"] == "COMPLETED"

    r_list = client_a.get("/api/v1/documents")
    assert r_list.status_code == 200
    assert r_list.json()["totalItems"] == 1

    r_get = client_a.get(f"/api/v1/documents/{doc_id}")
    assert r_get.status_code == 200
    assert r_get.json()["Document : "]["id"] == doc_id

    # 3. Cross-user isolation check: User B cannot read or delete User A's document
    client_b = make_client()
    user_b = unique_user_payload()
    assert client_b.post("/api/v1/auth/register", json=user_b).status_code == 201
    try:
        assert client_b.get(f"/api/v1/documents/{doc_id}").status_code == 404
        assert client_b.delete(f"/api/v1/documents/{doc_id}").status_code == 404
    finally:
        client_b.delete("/api/v1/users/me")

    # 4. Transition: Ingested -> Deleted
    r_del = client_a.delete(f"/api/v1/documents/{doc_id}")
    assert r_del.status_code == 204

    assert client_a.get(f"/api/v1/documents/{doc_id}").status_code == 404
    assert client_a.get("/api/v1/documents").json()["totalItems"] == 0


def test_document_delete_and_upload_cache_invalidation_transitions(registered_user):
    """
    State Transitions:
      1. Upload Doc A -> Chat succeeds (200 SSE) -> Delete Doc A -> new uncached query returns 404.
      2. Upload Doc B -> ask question (cached) -> Upload Doc C (invalidates cache) -> fresh SSE includes Doc C.
    """
    client, _, _ = registered_user
    conv = client.post("/api/v1/conversations", json={"title": "Doc Cache Lifecycle"}).json()
    conv_id = conv["id"]

    # Upload Doc A
    r_up_a = client.post(
        "/api/v1/documents",
        files=[("file", ("doc_a.txt", make_txt_bytes("Alpha protocol uses port 7443 for vector sync. " * 12), "text/plain"))],
    )
    assert r_up_a.status_code == 201
    doc_a_id = r_up_a.json()["Documents : "][0]["id"]

    sse1 = client.stream_chat(conv_id, "Which port does Alpha protocol use for vector sync?")
    assert sse1.status_code == 200

    # Delete Doc A -> uncached question now finds 0 documents -> 404
    assert client.delete(f"/api/v1/documents/{doc_a_id}").status_code == 204
    sse_after_del = client.stream_chat(conv_id, "Tell me something completely new about Beta module.")
    assert sse_after_del.status_code == 404

    # Upload Doc B and cache a question, then upload Doc C (triggers cache deletion)
    assert client.post(
        "/api/v1/documents",
        files=[("file", ("doc_b.txt", make_txt_bytes(), "text/plain"))],
    ).status_code == 201
    assert client.stream_chat(conv_id, "How does RAG Hub ground answers?").status_code == 200

    assert client.post(
        "/api/v1/documents",
        files=[("file", ("doc_c.txt", make_txt_bytes("RAG Hub also supports DOCX and PDF parsing via Tika. " * 10), "text/plain"))],
    ).status_code == 201

    sse_recomputed = client.stream_chat(conv_id, "How does RAG Hub ground answers?")
    assert sse_recomputed.status_code == 200
    assert any(e.event == "sources" for e in sse_recomputed.events)
