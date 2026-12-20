"""
Shared fixtures and black-box HTTP/SSE client for RAG Hub tests.

Handles two implementation-agnostic transport requirements:
1. Secure cookies over local HTTP: RagHub sets `Secure` on JWT cookies; this
   client captures `Set-Cookie` headers and forwards them over `http://localhost`
   just like a browser over HTTPS, while recording cookie attributes for
   security assertions.
2. IP rate-limit isolation: `IpRateLimitingFilter` enforces 10 req/min per IP
   (reading `X-Forwarded-For`). Each test client uses a unique simulated IP so
   functional tests do not trip rate limits, while rate-limit tests pin one IP.
"""

from __future__ import annotations

import io
import itertools
import json
import os
import socket
import uuid
import zipfile
from dataclasses import dataclass, field
from http.cookies import SimpleCookie
from pathlib import Path
from typing import Any

import httpx
import pytest


def pytest_configure(config: pytest.Config) -> None:
    """Ensure HTML report always lands inside blackbox_tests/reports/report.html."""
    if not getattr(config.option, "htmlpath", None):
        report_dir = Path(__file__).resolve().parent / "reports"
        report_dir.mkdir(parents=True, exist_ok=True)
        config.option.htmlpath = str(report_dir / "report.html")


DEFAULT_BASE_URL = os.environ.get("RAG_HUB_BASE_URL", "http://127.0.0.1:8080")
VALID_PASSWORD = "ValidPass1!"

_ip_counter = itertools.count(1)


def next_test_ip() -> str:
    n = next(_ip_counter)
    octet3 = (n // 250) % 250 + 1
    octet4 = (n % 250) + 1
    return f"127.42.{octet3}.{octet4}"


def _can_bind_ip(ip: str) -> bool:
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
            s.bind((ip, 0))
        return True
    except OSError:
        return False


def unique_user_payload(password: str = VALID_PASSWORD) -> dict[str, str]:
    suffix = uuid.uuid4().hex[:10]
    return {
        "email": f"bb_{suffix}@example.com",
        "username": f"bb_user_{suffix}",
        "password": password,
        "confirmPassword": password,
    }


@dataclass
class SseEvent:
    event: str
    data: str


@dataclass
class SseResult:
    status_code: int
    headers: httpx.Headers
    events: list[SseEvent] = field(default_factory=list)
    raw_body: str = ""


class RagHubClient:
    """Black-box HTTP/SSE client with explicit cookie and source-IP management."""

    def __init__(self, base_url: str = DEFAULT_BASE_URL, forwarded_ip: str | None = None, timeout: float = 30.0):
        self.base_url = base_url.rstrip("/")
        self._timeout = timeout
        self._forwarded_ip: str | None = None
        self._client: httpx.Client | None = None
        self.cookies: dict[str, str] = {}
        self.cookie_attributes: dict[str, dict[str, Any]] = {}
        self.set_source_ip(forwarded_ip)

    @property
    def forwarded_ip(self) -> str | None:
        return self._forwarded_ip

    @forwarded_ip.setter
    def forwarded_ip(self, value: str | None) -> None:
        self.set_source_ip(value)

    def set_source_ip(self, ip: str | None) -> None:
        if self._client is not None:
            self._client.close()
        self._forwarded_ip = ip
        target_url = self.base_url
        transport: httpx.HTTPTransport | None = None
        if ip and ip.startswith("127.") and _can_bind_ip(ip):
            target_url = target_url.replace("://localhost", "://127.0.0.1")
            transport = httpx.HTTPTransport(local_address=ip)
        self._client = httpx.Client(base_url=target_url, timeout=self._timeout, transport=transport)

    def close(self) -> None:
        if self._client is not None:
            self._client.close()

    def _build_headers(self, extra_headers: dict[str, str] | None = None) -> dict[str, str]:
        headers: dict[str, str] = {}
        if self.forwarded_ip:
            headers["X-Forwarded-For"] = self.forwarded_ip
        if self.cookies:
            headers["Cookie"] = "; ".join(f"{k}={v}" for k, v in self.cookies.items())
        if extra_headers:
            headers.update(extra_headers)
        return headers

    def _capture_cookies(self, response: httpx.Response) -> None:
        raw_headers = response.headers.get_list("set-cookie")
        for raw in raw_headers:
            parsed = SimpleCookie()
            parsed.load(raw)
            for name, morsel in parsed.items():
                max_age = morsel["max-age"]
                lower_raw = raw.lower()
                self.cookie_attributes[name] = {
                    "value": morsel.value,
                    "httponly": "httponly" in lower_raw,
                    "secure": "secure" in lower_raw,
                    "samesite": morsel["samesite"],
                    "max_age": max_age,
                    "path": morsel["path"],
                    "raw": raw,
                }
                if max_age == "0" or morsel.value == "":
                    self.cookies.pop(name, None)
                else:
                    self.cookies[name] = morsel.value

    def request(self, method: str, path: str, **kwargs: Any) -> httpx.Response:
        extra_headers = kwargs.pop("headers", None)
        headers = self._build_headers(extra_headers)
        response = self._client.request(method, path, headers=headers, **kwargs)
        self._capture_cookies(response)
        return response

    def get(self, path: str, **kwargs: Any) -> httpx.Response:
        return self.request("GET", path, **kwargs)

    def post(self, path: str, **kwargs: Any) -> httpx.Response:
        return self.request("POST", path, **kwargs)

    def put(self, path: str, **kwargs: Any) -> httpx.Response:
        return self.request("PUT", path, **kwargs)

    def delete(self, path: str, **kwargs: Any) -> httpx.Response:
        return self.request("DELETE", path, **kwargs)

    def stream_chat(self, conversation_id: str, message: str) -> SseResult:
        headers = self._build_headers({"Accept": "text/event-stream"})
        events: list[SseEvent] = []
        raw_lines: list[str] = []

        with self._client.stream(
            "POST",
            f"/api/v1/conversations/{conversation_id}/messages",
            json={"message": message},
            headers=headers,
        ) as resp:
            if resp.status_code != 200:
                body = resp.read().decode("utf-8", errors="replace")
                return SseResult(status_code=resp.status_code, headers=resp.headers, raw_body=body)

            current_event = "message"
            current_data: list[str] = []

            for line in resp.iter_lines():
                raw_lines.append(line)
                if line == "":
                    if current_data:
                        events.append(SseEvent(event=current_event, data="\n".join(current_data)))
                        current_event = "message"
                        current_data = []
                elif line.startswith("event:"):
                    current_event = line[len("event:"):].strip()
                elif line.startswith("data:"):
                    current_data.append(line[len("data:"):].strip())

            if current_data:
                events.append(SseEvent(event=current_event, data="\n".join(current_data)))

        return SseResult(
            status_code=200,
            headers=resp.headers,
            events=events,
            raw_body="\n".join(raw_lines),
        )


# ---------------------------------------------------------------------------
# Minimal Synthetic File Generators (Black-Box Test Fixtures)
# ---------------------------------------------------------------------------

def make_txt_bytes(text: str | None = None) -> bytes:
    if text is None:
        text = (
            "RAG Hub Enterprise Knowledge Base Document. "
            "Retrieval-Augmented Generation combines vector similarity search with "
            "large language models to produce grounded answers with source attribution. "
        ) * 5
    return text.encode("utf-8")


def make_pdf_bytes(text: str = "RAG Hub PDF test document content for black-box verification.") -> bytes:
    """Build a minimal valid single-page PDF 1.4 file with extractable text."""
    safe_text = text.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
    # Repeat lines to ensure sufficient extractable text for chunking
    lines = " ".join([safe_text] * 10)
    stream_content = f"BT\n/F1 12 Tf\n72 720 Td\n({lines}) Tj\nET\n".encode("latin-1", errors="replace")

    objects = [
        b"1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n",
        b"2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n",
        b"3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
        b"/Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>\nendobj\n",
        f"4 0 obj\n<< /Length {len(stream_content)} >>\nstream\n".encode("ascii")
        + stream_content
        + b"endstream\nendobj\n",
        b"5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n",
    ]

    buf = io.BytesIO()
    buf.write(b"%PDF-1.4\n")
    offsets: list[int] = [0]
    for obj in objects:
        offsets.append(buf.tell())
        buf.write(obj)

    xref_pos = buf.tell()
    buf.write(f"xref\n0 {len(offsets)}\n".encode("ascii"))
    buf.write(b"0000000000 65535 f \n")
    for off in offsets[1:]:
        buf.write(f"{off:010d} 00000 n \n".encode("ascii"))

    buf.write(
        f"trailer\n<< /Size {len(offsets)} /Root 1 0 R >>\nstartxref\n{xref_pos}\n%%EOF\n".encode("ascii")
    )
    return buf.getvalue()


def make_docx_bytes(text: str | None = None) -> bytes:
    """Build a minimal valid OOXML .docx archive in memory."""
    if text is None:
        text = (
            "RAG Hub DOCX specification document. "
            "Vector embeddings enable semantic document retrieval across uploaded files. "
        ) * 6

    content_types = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
        '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
        '<Default Extension="xml" ContentType="application/xml"/>'
        '<Override PartName="/word/document.xml" '
        'ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'
        "</Types>"
    )
    rels = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        '<Relationship Id="rId1" '
        'Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" '
        'Target="word/document.xml"/>'
        "</Relationships>"
    )
    document_xml = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
        "<w:body><w:p><w:r><w:t>"
        f"{text}"
        "</w:t></w:r></w:p></w:body></w:document>"
    )

    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("[Content_Types].xml", content_types)
        zf.writestr("_rels/.rels", rels)
        zf.writestr("word/document.xml", document_xml)
    return buf.getvalue()


# ---------------------------------------------------------------------------
# Pytest Fixtures
# ---------------------------------------------------------------------------

@pytest.fixture()
def client():
    """Unauthenticated RagHubClient with an isolated simulated IP per test."""
    c = RagHubClient(forwarded_ip=next_test_ip())
    yield c
    c.close()


@pytest.fixture()
def make_client():
    """Factory fixture for creating multiple independent black-box clients in one test."""
    created: list[RagHubClient] = []

    def _factory(forwarded_ip: str | None = None) -> RagHubClient:
        ip = forwarded_ip if forwarded_ip is not None else next_test_ip()
        c = RagHubClient(forwarded_ip=ip)
        created.append(c)
        return c

    yield _factory

    for c in created:
        c.close()


@pytest.fixture()
def registered_user(make_client):
    """Registers a fresh user and cleans it up via DELETE /api/v1/users/me on teardown."""
    c = make_client()
    payload = unique_user_payload()
    resp = c.post("/api/v1/auth/register", json=payload)
    assert resp.status_code == 201, f"Fixture registration failed: {resp.status_code} {resp.text}"
    user_info = resp.json()["user"]
    yield c, payload, user_info

    # Best-effort cleanup (rotate source IP so teardown is never blocked by rate limits)
    c.set_source_ip(next_test_ip())
    if "accessToken" not in c.cookies:
        c.post("/api/v1/auth/login", json={"email": payload["email"], "password": payload["password"]})
    if "accessToken" in c.cookies:
        c.delete("/api/v1/users/me")
