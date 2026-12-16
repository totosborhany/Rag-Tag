"""
Black-box Equivalence Partitioning (EP) & Boundary Value Analysis (BVA) tests
for Document endpoints (/api/v1/documents/**).

Tests requiring vector embedding / Tika ingestion are marked `@pytest.mark.rag`
so offline runs can exclude them with `-m "not rag"`.
"""

from __future__ import annotations

import uuid

import pytest

from conftest import make_docx_bytes, make_pdf_bytes, make_txt_bytes

pytestmark = pytest.mark.ep_bva


# ---------------------------------------------------------------------------
# POST /api/v1/documents — File Count & Format EP / BVA
# ---------------------------------------------------------------------------

def test_upload_exceeding_max_file_count_6_returns_400(registered_user):
    """BVA: MAX_FILE_COUNT = 5 -> 6 files must be rejected with 400 before ingestion."""
    client, _, _ = registered_user
    txt = make_txt_bytes()
    files = [("file", (f"doc_{i}.txt", txt, "text/plain")) for i in range(6)]

    resp = client.post("/api/v1/documents", files=files)
    assert resp.status_code == 400


@pytest.mark.parametrize(
    "filename,content,mime_type",
    [
        ("malware.exe", b"MZ-fake-binary", "application/octet-stream"),
        ("avatar.png", b"\x89PNG\r\n\x1a\n", "image/png"),
        ("noextension", b"plain bytes", "application/octet-stream"),
    ],
)
def test_upload_unsupported_file_types_return_400(registered_user, filename, content, mime_type):
    """EP: Unsupported extensions & MIME types must be rejected with 400."""
    client, _, _ = registered_user
    resp = client.post("/api/v1/documents", files=[("file", (filename, content, mime_type))])
    assert resp.status_code == 400


def test_upload_oversized_file_over_10mb_returns_413(registered_user):
    """BVA: spring.servlet.multipart.max-file-size=10MB -> >10MB must return 413."""
    client, _, _ = registered_user
    oversized = b"A" * (10 * 1024 * 1024 + 1024)
    resp = client.post(
        "/api/v1/documents",
        files=[("file", ("large.txt", oversized, "text/plain"))],
    )
    assert resp.status_code == 413


@pytest.mark.rag
def test_upload_blank_whitespace_txt_returns_422(registered_user):
    """BVA: Non-empty file containing zero extractable text chunks -> 422."""
    client, _, _ = registered_user
    resp = client.post(
        "/api/v1/documents",
        files=[("file", ("blank.txt", b"     \n\n\t   ", "text/plain"))],
    )
    assert resp.status_code == 422


@pytest.mark.rag
@pytest.mark.parametrize(
    "filename,builder,mime_type",
    [
        ("sample.txt", make_txt_bytes, "text/plain"),
        ("sample.pdf", make_pdf_bytes, "application/pdf"),
        ("sample.docx", make_docx_bytes, "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    ],
)
def test_upload_supported_file_formats_return_201(registered_user, filename, builder, mime_type):
    """EP: Valid .txt, .pdf, and .docx documents are ingested and return 201."""
    client, _, _ = registered_user
    resp = client.post("/api/v1/documents", files=[("file", (filename, builder(), mime_type))])
    assert resp.status_code == 201, f"{resp.status_code}: {resp.text}"


@pytest.mark.rag
def test_upload_boundary_5_files_returns_201(registered_user):
    """BVA: Exactly MAX_FILE_COUNT (5) valid files must succeed with 201."""
    client, _, _ = registered_user
    txt = make_txt_bytes()
    files = [("file", (f"batch_{i}.txt", txt, "text/plain")) for i in range(5)]

    resp = client.post("/api/v1/documents", files=files)
    assert resp.status_code == 201, f"{resp.status_code}: {resp.text}"


# ---------------------------------------------------------------------------
# GET /api/v1/documents & /{id} — Pagination & Path Parameter BVA
# ---------------------------------------------------------------------------

@pytest.mark.parametrize(
    "page,size,expected_page_size",
    [
        (0, 1, 1),
        (0, 10, 10),
        (1, 5, 5),
    ],
)
def test_list_documents_pagination_boundaries(registered_user, page, size, expected_page_size):
    client, _, _ = registered_user
    resp = client.get("/api/v1/documents", params={"page": page, "size": size})
    assert resp.status_code == 200
    body = resp.json()
    assert body["currentPage"] == page
    assert body["pageSize"] == expected_page_size
    assert isinstance(body["documents"], list)


@pytest.mark.parametrize(
    "doc_id",
    [
        "not-a-uuid",
        str(uuid.uuid4()),
    ],
)
def test_get_and_delete_document_invalid_or_missing_id_returns_404(registered_user, doc_id):
    client, _, _ = registered_user
    r_get = client.get(f"/api/v1/documents/{doc_id}")
    assert r_get.status_code == 404

    r_del = client.delete(f"/api/v1/documents/{doc_id}")
    assert r_del.status_code == 404
