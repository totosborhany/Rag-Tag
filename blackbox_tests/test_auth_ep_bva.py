"""
Black-box Equivalence Partitioning (EP) & Boundary Value Analysis (BVA) tests
for Authentication endpoints (/api/v1/auth/**).
"""

from __future__ import annotations

import uuid

import pytest

from conftest import VALID_PASSWORD, unique_user_payload

pytestmark = pytest.mark.ep_bva


# ---------------------------------------------------------------------------
# POST /api/v1/auth/register — EP & BVA
# ---------------------------------------------------------------------------

@pytest.mark.parametrize(
    "case_id,password,confirm_password,expected_status",
    [
        # Valid boundary: exactly 8 chars meeting all character classes
        ("BVA_pw_len_8_valid", "Abcdef1!", "Abcdef1!", 201),
        # Valid partition: longer strong password with allowed special chars
        ("EP_pw_strong_valid", "StrongP@ssw0rd_99", "StrongP@ssw0rd_99", 201),
        # Invalid boundary: 7 chars (below min=8)
        ("BVA_pw_len_7_invalid", "Abcde1!", "Abcde1!", 400),
        # Invalid partitions: missing required character classes
        ("EP_pw_no_digit", "Abcdefg!", "Abcdefg!", 400),
        ("EP_pw_no_upper", "abcdef1!", "abcdef1!", 400),
        ("EP_pw_no_lower", "ABCDEF1!", "ABCDEF1!", 400),
        ("EP_pw_no_special", "Abcdef12", "Abcdef12", 400),
        # Invalid partition: blank / whitespace
        ("EP_pw_blank", "        ", "        ", 400),
        # Invalid partition: password and confirmPassword mismatch
        ("EP_pw_mismatch", "ValidPass1!", "ValidPass2!", 400),
    ],
)
def test_register_password_ep_bva(make_client, case_id, password, confirm_password, expected_status):
    client = make_client()
    payload = unique_user_payload()
    payload["password"] = password
    payload["confirmPassword"] = confirm_password

    resp = client.post("/api/v1/auth/register", json=payload)
    assert resp.status_code == expected_status, f"[{case_id}] {resp.status_code}: {resp.text}"

    if expected_status == 201:
        body = resp.json()
        assert body["user"]["email"] == payload["email"]
        assert body["user"]["username"] == payload["username"]
        assert "accessToken" in client.cookies
        assert "refreshToken" in client.cookies
        # Cleanup
        client.delete("/api/v1/users/me")


@pytest.mark.parametrize(
    "case_id,field,bad_value",
    [
        ("EP_email_blank", "email", ""),
        ("EP_email_whitespace", "email", "   "),
        ("EP_username_blank", "username", ""),
        ("EP_username_whitespace", "username", "   "),
    ],
)
def test_register_required_fields_invalid_partitions(client, case_id, field, bad_value):
    payload = unique_user_payload()
    payload[field] = bad_value

    resp = client.post("/api/v1/auth/register", json=payload)
    assert resp.status_code == 400, f"[{case_id}] {resp.status_code}: {resp.text}"


def test_register_duplicate_email_and_username_conflict(registered_user, make_client):
    _, existing, _ = registered_user

    # Duplicate email partition -> 409
    c1 = make_client()
    dup_email = unique_user_payload()
    dup_email["email"] = existing["email"]
    r1 = c1.post("/api/v1/auth/register", json=dup_email)
    assert r1.status_code == 409

    # Duplicate username partition -> 409
    c2 = make_client()
    dup_user = unique_user_payload()
    dup_user["username"] = existing["username"]
    r2 = c2.post("/api/v1/auth/register", json=dup_user)
    assert r2.status_code == 409


def test_register_malformed_json_returns_400(client):
    resp = client.post(
        "/api/v1/auth/register",
        content="{not-valid-json",
        headers={"Content-Type": "application/json"},
    )
    assert resp.status_code == 400


# ---------------------------------------------------------------------------
# POST /api/v1/auth/login — EP & BVA
# ---------------------------------------------------------------------------

def test_login_valid_and_invalid_partitions(registered_user, make_client):
    _, user_data, _ = registered_user

    # Valid credentials -> 200 + cookies
    c_ok = make_client()
    r_ok = c_ok.post("/api/v1/auth/login", json={"email": user_data["email"], "password": user_data["password"]})
    assert r_ok.status_code == 200
    assert "accessToken" in c_ok.cookies
    assert "refreshToken" in c_ok.cookies

    # Wrong password -> 401
    c_bad_pw = make_client()
    r_bad_pw = c_bad_pw.post("/api/v1/auth/login", json={"email": user_data["email"], "password": "WrongPass1!"})
    assert r_bad_pw.status_code == 401

    # Non-existent email -> 401
    c_bad_email = make_client()
    r_bad_email = c_bad_email.post(
        "/api/v1/auth/login",
        json={"email": f"missing_{uuid.uuid4().hex}@example.com", "password": VALID_PASSWORD},
    )
    assert r_bad_email.status_code == 401


@pytest.mark.parametrize(
    "email,password",
    [
        ("", VALID_PASSWORD),
        ("   ", VALID_PASSWORD),
        ("user@example.com", ""),
        ("user@example.com", "   "),
    ],
)
def test_login_blank_fields_return_400(client, email, password):
    resp = client.post("/api/v1/auth/login", json={"email": email, "password": password})
    assert resp.status_code == 400


# ---------------------------------------------------------------------------
# POST /api/v1/auth/forgot-password & /reset-password — EP & BVA
# ---------------------------------------------------------------------------

@pytest.mark.parametrize(
    "payload,expected_status",
    [
        ({}, 400),
        ({"email": ""}, 400),
        ({"email": "   "}, 400),
        ({"email": "nonexistent_blackbox_user@example.com"}, 400),
    ],
)
def test_forgot_password_invalid_partitions(client, payload, expected_status):
    resp = client.post("/api/v1/auth/forgot-password", json=payload)
    assert resp.status_code == expected_status


@pytest.mark.parametrize(
    "token,new_pw,confirm_pw,expected_status",
    [
        # Invalid/unknown token with valid password format -> 401
        ("invalid-reset-token", "NewPass1!", "NewPass1!", 401),
        # Weak password (7 chars) caught by @Valid before token check -> 400
        ("some-token", "Short1!", "Short1!", 400),
        # Blank password caught by @Valid -> 400
        ("some-token", "", "", 400),
    ],
)
def test_reset_password_ep_bva(client, token, new_pw, confirm_pw, expected_status):
    resp = client.post(
        "/api/v1/auth/reset-password",
        params={"token": token},
        json={"newPassword": new_pw, "confirmNewPassword": confirm_pw},
    )
    assert resp.status_code == expected_status


def test_reset_password_missing_token_param_returns_400(client):
    """EP: Missing required query parameter `token` should return 400 (not 500)."""
    resp = client.post(
        "/api/v1/auth/reset-password",
        json={"newPassword": "NewPass1!", "confirmNewPassword": "NewPass1!"},
    )
    assert resp.status_code == 400


@pytest.mark.parametrize("null_field", ["email", "username", "password", "confirmPassword"])
def test_register_null_fields_return_400(client, null_field):
    payload = unique_user_payload()
    payload[null_field] = None  # type: ignore[assignment]
    resp = client.post("/api/v1/auth/register", json=payload)
    assert resp.status_code == 400


def test_unauthenticated_logout_does_not_crash_500(client):
    """State/Error-Guessing: Unauthenticated POST /logout should return 200 or 401, never 500."""
    resp = client.post("/api/v1/auth/logout")
    assert resp.status_code in (200, 401)
