"""
Black-box State Transition Testing for Authentication & User Account Lifecycles.

State Machine Verified:
  Unauthenticated
    --[POST /register (201)]--> Authenticated (cookies set: HttpOnly, SameSite=Strict)
    --[POST /refresh (200)]--> TokenRotated (new cookies; old refreshToken rejected -> 401)
    --[POST /logout (200)]--> Unauthenticated (cookies cleared Max-Age=0; /users/me -> 401)
    --[POST /login (200)]--> Authenticated
    --[PUT /users/me/password (200)]--> PasswordUpdated (old pw -> 401, new pw -> 200)
    --[DELETE /users/me (204)]--> Deleted (cookies cleared; /users/me -> 401, /login -> 401)
"""

from __future__ import annotations

import pytest

from conftest import unique_user_payload

pytestmark = pytest.mark.state_transition


def test_unauthenticated_state_blocks_protected_endpoints(client):
    assert client.get("/api/v1/users/me").status_code == 401
    assert client.get("/api/v1/documents").status_code == 401
    assert client.get("/api/v1/conversations").status_code == 401
    assert client.post("/api/v1/auth/refresh").status_code == 401


def test_auth_full_state_transition_lifecycle(make_client):
    client = make_client()
    user = unique_user_payload()

    # 1. State: Unauthenticated -> Authenticated via Register
    r_reg = client.post("/api/v1/auth/register", json=user)
    assert r_reg.status_code == 201
    assert "accessToken" in client.cookies
    assert "refreshToken" in client.cookies
    assert client.cookie_attributes["accessToken"]["httponly"] is True
    assert client.cookie_attributes["refreshToken"]["httponly"] is True
    assert client.cookie_attributes["accessToken"]["samesite"].lower() == "strict"
    assert client.cookie_attributes["refreshToken"]["samesite"].lower() == "strict"

    r_me = client.get("/api/v1/users/me")
    assert r_me.status_code == 200
    assert r_me.json()["user"]["email"] == user["email"]

    # 2. State: Authenticated -> TokenRotated via Refresh (Atomic Rotation)
    old_refresh = client.cookies["refreshToken"]
    r_ref = client.post("/api/v1/auth/refresh")
    assert r_ref.status_code == 200
    new_refresh = client.cookies["refreshToken"]
    assert new_refresh

    # Replay of predecessor refreshToken must be rejected (401)
    replay_client = make_client()
    replay_client.cookies["refreshToken"] = old_refresh
    r_replay = replay_client.post("/api/v1/auth/refresh")
    assert r_replay.status_code == 401

    # 3. State: TokenRotated -> Unauthenticated via Logout
    r_logout = client.post("/api/v1/auth/logout")
    assert r_logout.status_code == 200
    assert client.cookie_attributes["accessToken"]["max_age"] == "0"
    assert client.cookie_attributes["refreshToken"]["max_age"] == "0"
    assert client.get("/api/v1/users/me").status_code == 401

    # Old refresh token must no longer work after logout (deleted from Redis)
    stale_client = make_client()
    stale_client.cookies["refreshToken"] = new_refresh
    assert stale_client.post("/api/v1/auth/refresh").status_code == 401

    # 4. State: Unauthenticated -> Authenticated via Login
    r_login = client.post("/api/v1/auth/login", json={"email": user["email"], "password": user["password"]})
    assert r_login.status_code == 200
    assert client.get("/api/v1/users/me").status_code == 200

    # 5. State: PasswordUpdated -> old password rejected, new password accepted
    new_password = "RotatedPass1!"
    r_pw = client.put(
        "/api/v1/users/me/password",
        json={
            "oldPassword": user["password"],
            "newPassword": new_password,
            "confirmNewPassword": new_password,
        },
    )
    assert r_pw.status_code == 200

    check_old = make_client()
    assert check_old.post("/api/v1/auth/login", json={"email": user["email"], "password": user["password"]}).status_code == 401

    check_new = make_client()
    assert check_new.post("/api/v1/auth/login", json={"email": user["email"], "password": new_password}).status_code == 200

    # 6. State: Authenticated -> Deleted via DELETE /api/v1/users/me
    r_del = client.delete("/api/v1/users/me")
    assert r_del.status_code == 204
    assert client.cookie_attributes["accessToken"]["max_age"] == "0"
    assert client.get("/api/v1/users/me").status_code == 401
    assert check_new.post("/api/v1/auth/login", json={"email": user["email"], "password": new_password}).status_code == 401


def test_tampered_access_cookie_transitions_to_401(registered_user, make_client):
    _, _, _ = registered_user
    bad_client = make_client()
    bad_client.cookies["accessToken"] = "tampered.jwt.token"
    assert bad_client.get("/api/v1/users/me").status_code == 401


def test_email_update_transitions_login_credentials(registered_user, make_client):
    """State Transition: Updating email invalidates login with old email and enables new email."""
    client, user_data, _ = registered_user
    new_email = f"changed_{user_data['username']}@example.com"

    r_up = client.put("/api/v1/users/me", json={"email": new_email, "username": None})
    assert r_up.status_code == 200
    assert r_up.json()["user"]["email"] == new_email

    c_old = make_client()
    assert c_old.post("/api/v1/auth/login", json={"email": user_data["email"], "password": user_data["password"]}).status_code == 401

    c_new = make_client()
    assert c_new.post("/api/v1/auth/login", json={"email": new_email, "password": user_data["password"]}).status_code == 200
