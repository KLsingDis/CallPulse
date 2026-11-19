from __future__ import annotations

from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

from conftest import register

from app.db import query_all
from app.services import writer
from app.services.tencent_docs import TencentDocsError

TZ = ZoneInfo("Asia/Shanghai")


def _upload(client, headers, captured, slot, client_id, outgoing):
    response = client.post(
        "/api/v1/uploads",
        headers=headers,
        json={
            "uploads": [
                {
                    "clientId": client_id,
                    "date": captured.date().isoformat(),
                    "slot": slot,
                    "capturedAt": captured.isoformat(timespec="seconds"),
                    "outgoing": outgoing,
                    "incoming": 8,
                    "durationSec": 5421,
                    "connected": min(30, outgoing + 8),
                    "dedupMinutes": 5,
                    "filterShortNumber": True,
                }
            ]
        },
    )
    assert response.status_code == 202, response.get_json()
    body = response.get_json()["data"]
    assert not body["rejected"], body["rejected"]


def test_writer_appends_detail_and_updates_daily(app, client, fake_tencent, monkeypatch):
    token = register(client)["token"]
    headers = {"Authorization": f"Bearer {token}"}
    now = datetime.now(TZ)

    _upload(client, headers, now, "12:00", "client-0001", 36)
    monkeypatch.setattr(writer, "get_client", lambda _app: fake_tencent)

    with app.app_context():
        stats = writer.flush_once(app)
    assert stats["written"] == 2, stats

    detail = fake_tencent.rows[("file-a", "D1")]
    assert len(detail) == 1
    assert detail[0][5]["value"] == 36

    month = now.date().isoformat()[:7]
    daily_sheet = fake_tencent.sheets[("file-a", f"日汇总-{month}")]
    daily = fake_tencent.rows[("file-a", daily_sheet)]
    assert len(daily) == 2  # header + one person-day row
    assert daily[1][4]["value"] == 36

    _upload(client, headers, now + timedelta(minutes=1), "17:50", "client-0002", 52)
    with app.app_context():
        writer.flush_once(app)

    assert len(fake_tencent.rows[("file-a", "D1")]) == 2
    daily = fake_tencent.rows[("file-a", daily_sheet)]
    assert len(daily) == 2
    assert daily[1][4]["value"] == 52
    assert daily[1][9]["value"] == 2  # 上报次数

    with app.app_context():
        queued = query_all("SELECT status FROM write_queue")
    assert all(row["status"] == "done" for row in queued)


def test_writer_retries_on_api_error(app, client, fake_tencent, monkeypatch):
    token = register(client)["token"]
    headers = {"Authorization": f"Bearer {token}"}
    _upload(client, headers, datetime.now(TZ), "12:00", "client-0003", 20)

    with app.app_context():
        queued = query_all("SELECT id, target FROM write_queue")
    assert queued, "upload should enqueue writes"

    class Broken(fake_tencent.__class__):
        def update_ranges(self, file_id, ops):
            raise TencentDocsError("模拟限频", 429)

    monkeypatch.setattr(writer, "get_client", lambda _app: Broken())
    with app.app_context():
        stats = writer.flush_once(app)
    assert stats["written"] == 0

    with app.app_context():
        rows = query_all("SELECT status, attempts, last_error FROM write_queue")
    assert rows
    assert all(row["status"] == "pending" for row in rows)
    assert all(row["attempts"] == 1 for row in rows)
    assert "模拟限频" in rows[0]["last_error"]
