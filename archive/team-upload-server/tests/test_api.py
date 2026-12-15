from __future__ import annotations

from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

from conftest import register

TZ = ZoneInfo("Asia/Shanghai")


def _payload(captured: datetime, *, slot="12:00", client_id="client-0001", outgoing=36):
    return {
        "uploads": [
            {
                "clientId": client_id,
                "date": captured.date().isoformat(),
                "slot": slot,
                "capturedAt": captured.isoformat(timespec="seconds"),
                "outgoing": outgoing,
                "incoming": 8,
                "durationSec": 5421,
                "connected": 30,
                "dedupMinutes": 5,
                "filterShortNumber": True,
            }
        ]
    }


def test_register_and_config(client):
    data = register(client)
    assert data["company"]["id"] == "A"
    assert data["slots"] == ["12:00", "17:50"]
    assert data["token"]

    response = client.get(
        "/api/v1/config", headers={"Authorization": f"Bearer {data['token']}"}
    )
    assert response.status_code == 200
    body = response.get_json()["data"]
    assert body["employee"]["name"] == "张三"
    assert body["dedupMinutes"] == 5


def test_auth_required(client):
    assert client.get("/api/v1/config").status_code == 401
    response = client.post("/api/v1/uploads", json={"uploads": []})
    assert response.status_code == 401


def test_upload_is_idempotent(client):
    token = register(client)["token"]
    headers = {"Authorization": f"Bearer {token}"}
    captured = datetime.now(TZ)
    body = _payload(captured)

    first = client.post("/api/v1/uploads", json=body, headers=headers)
    assert first.status_code == 202, first.get_json()
    assert first.get_json()["data"]["accepted"][0]["status"] == "queued"

    again = client.post("/api/v1/uploads", json=body, headers=headers)
    assert again.status_code == 202
    assert again.get_json()["data"]["accepted"][0]["status"] == "duplicate"

    listed = client.get(
        f"/api/v1/uploads?date={captured.date().isoformat()}", headers=headers
    )
    assert listed.status_code == 200
    assert len(listed.get_json()["data"]["items"]) == 1


def test_upload_rejects_bad_date(client):
    token = register(client)["token"]
    captured = datetime.now(TZ)
    body = _payload(captured)
    body["uploads"][0]["date"] = "2020-01-01"

    response = client.post(
        "/api/v1/uploads", json=body, headers={"Authorization": f"Bearer {token}"}
    )
    assert response.status_code == 202
    rejected = response.get_json()["data"]["rejected"]
    assert rejected and rejected[0]["code"] == "DATE_MISMATCH"


def test_upload_rejects_future(client):
    token = register(client)["token"]
    body = _payload(datetime.now(TZ) + timedelta(days=2))
    response = client.post(
        "/api/v1/uploads", json=body, headers={"Authorization": f"Bearer {token}"}
    )
    assert response.status_code == 202
    assert response.get_json()["data"]["rejected"][0]["code"] == "CAPTURED_AT_FUTURE"


def test_health(client):
    response = client.get("/api/v1/health")
    assert response.status_code == 200
    data = response.get_json()["data"]
    assert data["db"] == "ok"
    assert "queue" in data


def test_invite_code_required(app, client):
    from app.db import execute

    with app.app_context():
        execute("UPDATE companies SET invite_code = 'a-8f3c' WHERE id = 'A'")

    body = {
        "companyCode": "A",
        "name": "李四",
        "employeeNo": "A002",
        "deviceId": "device-0002",
    }
    denied = client.post("/api/v1/device/register", json=body)
    assert denied.status_code == 403
    assert denied.get_json()["error"]["code"] == "INVITE_INVALID"

    body["inviteCode"] = "a-8f3c"
    allowed = client.post("/api/v1/device/register", json=body)
    assert allowed.status_code == 200, allowed.get_json()
