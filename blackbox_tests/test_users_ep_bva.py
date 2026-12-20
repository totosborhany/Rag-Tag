"""
Black-box Equivalence Partitioning (EP) & Boundary Value Analysis (BVA) tests
for User Profile & Password endpoints (/api/v1/users/**).
"""

from __future__ import annotations

import uuid

import pytest

from conftest import VALID_PASSWORD, unique_user_payload

pytestmark = pytest.mark.ep_bva


# ---------------------------------------------------------------------------
# PUT /api/v1/users/me — EP
# ---------------------------------------------------------------------------

def test_update_user_all_null_fields_returns_400(registered_user):
    client, _, _ = registered_user
    resp = client.put("/api/v1/users/me", json={"email": None, "username": None})
    assert resp.status_code == 400


@pytest.mark.parametrize(
    "email_val,username_val",
    [
        ("", ""),
        ("   ", "   "),
        ("", None),
        (None, "   "),
    ],
)
def test_update_user_blank_strings_return_400(registered_user, email_val, username_val):
    """EP: Empty or whitespace-only profile updates must be rejected with 400."""
    client, _, _ = registered_user
    resp = client.put("/api/v1/users/me", json={"email": email_val, "username": username_val})
    assert resp.status_code == 400


def test_update_user_idempotent_same_values_returns_200(registered_user):
    """EP: Re-submitting the user's own current email/username must succeed (200, not 409)."""
    client, user_data, _ = registered_user
    resp = client.put(
        "/api/v1/users/me",
        json={"email": user_data["email"], "username": user_data["username"]},
    )
    assert resp.status_code == 200
    returned = resp.json()["user"]
    assert returned["email"] == user_data["email"]
    assert returned["username"] == user_data["username"]


@pytest.mark.parametrize(
    "update_mode",
    ["email_only", "username_only", "both"],
)
def test_update_user_valid_partitions(registered_user, update_mode):
    client, user_data, _ = registered_user
    suffix = uuid.uuid4().hex[:8]

    payload: dict[str, str | None] = {"email": None, "username": None}
    if update_mode in ("email_only", "both"):
        payload["email"] = f"updated_{suffix}@example.com"
    if update_mode in ("username_only", "both"):
        payload["username"] = f"updated_user_{suffix}"

    resp = client.put("/api/v1/users/me", json=payload)
    assert resp.status_code == 200
    returned = resp.json()["user"]

    expected_email = payload["email"] or user_data["email"]
    expected_username = payload["username"] or user_data["username"]
    assert returned["email"] == expected_email
    assert returned["username"] == expected_username


def test_update_user_duplicate_email_or_username_returns_409(registered_user, make_client):
    client_a, _, _ = registered_user

    # Register second user B
    client_b = make_client()
    user_b = unique_user_payload()
    r_reg = client_b.post("/api/v1/auth/register", json=user_b)
    assert r_reg.status_code == 201

    try:
        # User A attempts to take User B's email -> 409
        r_email = client_a.put("/api/v1/users/me", json={"email": user_b["email"], "username": None})
        assert r_email.status_code == 409

        # User A attempts to take User B's username -> 409
        r_username = client_a.put("/api/v1/users/me", json={"email": None, "username": user_b["username"]})
        assert r_username.status_code == 409
    finally:
        client_b.delete("/api/v1/users/me")


# ---------------------------------------------------------------------------
# PUT /api/v1/users/me/password — EP & BVA
# ---------------------------------------------------------------------------

@pytest.mark.parametrize(
    "case_id,old_pw,new_pw,confirm_pw,expected_status",
    [
        # Valid boundary: 8 chars meeting complexity rules
        ("BVA_new_pw_len_8_valid", VALID_PASSWORD, "NewPass1!", "NewPass1!", 200),
        # Invalid boundary: 7 chars -> 400
        ("BVA_new_pw_len_7_invalid", VALID_PASSWORD, "NewPa1!", "NewPa1!", 400),
        # Invalid partition: wrong oldPassword (still matches regex) -> 400
        ("EP_wrong_old_pw", "WrongOld1!", "NewPass1!", "NewPass1!", 400),
        # Invalid partition: newPassword != confirmNewPassword -> 400
        ("EP_new_pw_mismatch", VALID_PASSWORD, "NewPass1!", "OtherPass1!", 400),
        # Invalid partition: weak newPassword (no special char) -> 400
        ("EP_new_pw_no_special", VALID_PASSWORD, "NewPass12", "NewPass12", 400),
    ],
)
def test_update_password_ep_bva(registered_user, case_id, old_pw, new_pw, confirm_pw, expected_status):
    client, _, _ = registered_user
    resp = client.put(
        "/api/v1/users/me/password",
        json={
            "oldPassword": old_pw,
            "newPassword": new_pw,
            "confirmNewPassword": confirm_pw,
        },
    )
    assert resp.status_code == expected_status, f"[{case_id}] {resp.status_code}: {resp.text}"
