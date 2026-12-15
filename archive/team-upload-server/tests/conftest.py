from __future__ import annotations

import re
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from app import create_app
from app.db import execute
from app.utils import now_iso


class FakeTencent:
    """In-memory stand-in for TencentDocsClient."""

    def __init__(self) -> None:
        self.calls = 0
        self.sheets: dict[tuple[str, str], str] = {}
        self.rows: dict[tuple[str, str], dict[int, list]] = {}
        self._seq = 0

    def sheets_info(self, file_id: str) -> list[dict]:
        result = []
        for (fid, title), sheet_id in self.sheets.items():
            if fid != file_id:
                continue
            store = self.rows.get((file_id, sheet_id), {})
            result.append(
                {
                    "sheet_id": sheet_id,
                    "title": title,
                    "row_count": (max(store) + 1) if store else 0,
                    "row_total": 10000,
                    "column_total": 15,
                }
            )
        return result

    def add_sheet(self, file_id: str, title: str, rows: int = 10000, cols: int = 15) -> str:
        self._seq += 1
        sheet_id = f"S{self._seq}"
        self.sheets[(file_id, title)] = sheet_id
        self.rows[(file_id, sheet_id)] = {}
        return sheet_id

    def write_rows(self, file_id, sheet_id, start_row, rows):
        self.update_ranges(file_id, [(sheet_id, start_row, rows)])

    def update_ranges(self, file_id, ops):
        self.calls += 1
        for sheet_id, start_row, rows in ops:
            store = self.rows.setdefault((file_id, sheet_id), {})
            for offset, row in enumerate(rows):
                store[start_row + offset] = row

    def read_range(self, file_id, sheet_id, a1):
        match = re.match(r"A(\d+):O(\d+)", a1)
        start = int(match.group(1)) - 1 if match else 0
        store = self.rows.get((file_id, sheet_id), {})
        if not store:
            return {"startRow": start, "rows": []}
        last = max(store)
        rows = []
        for index in range(start, last + 1):
            if index not in store:
                continue
            rows.append(
                {
                    "values": [
                        {"cellValue": {"text": str(cell.get("value", ""))}}
                        for cell in store[index]
                    ]
                }
            )
        return {"startRow": start, "rows": rows}


@pytest.fixture
def app(tmp_path):
    app = create_app(
        {
            "TESTING": True,
            "ENABLE_SCHEDULER": False,
            "DB_PATH": str(tmp_path / "test.db"),
            "TOKEN_FILE": str(tmp_path / "td_token.json"),
            "SECRET_KEY": "test-secret",
            "AUTH_SECRET": "test-auth",
            "TD_CLIENT_ID": "test-client",
            "TD_CLIENT_SECRET": "test-secret",
            "TD_OPEN_ID": "test-open-id",
            "UPLOAD_MAX_SKEW_HOURS": 72,
        }
    )
    with app.app_context():
        execute(
            """
            INSERT INTO companies(
                id, name, file_id, doc_url, detail_sheet_id, detail_sheet_title,
                daily_prefix, configured_slots, enabled, created_at
            ) VALUES ('A', 'A公司', 'file-a', 'https://docs.qq.com/sheet/demo',
                      'D1', '明细', '日汇总-', '12:00,17:50', 1, ?)
            """,
            (now_iso(app.config["TZ"]),),
        )
    return app


@pytest.fixture
def client(app):
    return app.test_client()


@pytest.fixture
def fake_tencent():
    return FakeTencent()


def register(client, name="张三", device="device-0001"):
    response = client.post(
        "/api/v1/device/register",
        json={
            "companyCode": "A",
            "name": name,
            "employeeNo": "A001",
            "deviceId": device,
            "appVersion": "1.3.0",
        },
    )
    assert response.status_code == 200, response.get_json()
    return response.get_json()["data"]
