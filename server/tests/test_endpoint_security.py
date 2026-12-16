from __future__ import annotations

import tempfile
import unittest
from datetime import date, timedelta
from pathlib import Path
from unittest import mock

from fastapi.testclient import TestClient

from app import main as main_module
from app.config import Settings
from app.db import Database
from app.models import local_today


class EndpointSecurityTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.db = Database(str(Path(self.tmp.name) / "test.db"))
        self.db.init()
        main_module.app.state.db = self.db
        self.client = TestClient(main_module.app)
        self.settings = Settings(
            report_tokens="token-a:张三,token-b:李四",
            admin_token="admin-secret",
            feishu_bot_ingest_enabled=False,
        )

    def tearDown(self):
        self.tmp.cleanup()

    def _report(self, person: str = "张三", **overrides) -> dict:
        payload = {
            "person": person,
            "date": local_today().isoformat(),
            "outgoing": 10,
            "incoming": 2,
            "device_id": "device-12345678",
            "app_version": "1.4.0",
            "reported_at": "2026-12-16T10:00:00+08:00",
        }
        payload.update(overrides)
        return payload

    def test_healthz_is_minimal(self):
        response = self.client.get("/healthz")
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.json(), {"ok": True})

    def test_report_requires_valid_token(self):
        with mock.patch.object(main_module, "get_settings", return_value=self.settings):
            missing = self.client.post("/api/v1/reports", json=self._report())
            wrong = self.client.post(
                "/api/v1/reports",
                json=self._report(),
                headers={"Authorization": "Bearer wrong"},
            )
        self.assertEqual(missing.status_code, 401)
        self.assertEqual(wrong.status_code, 401)

    def test_bound_token_cannot_submit_another_person(self):
        with mock.patch.object(main_module, "get_settings", return_value=self.settings):
            response = self.client.post(
                "/api/v1/reports",
                json=self._report(person="李四"),
                headers={"Authorization": "Bearer token-a"},
            )
        self.assertEqual(response.status_code, 403)
        self.assertEqual(self.db.reports_for_date(local_today()), [])

    def test_bound_token_submits_only_own_person(self):
        with mock.patch.object(main_module, "get_settings", return_value=self.settings):
            response = self.client.post(
                "/api/v1/reports",
                json=self._report(),
                headers={"Authorization": "Bearer token-a"},
            )
        self.assertEqual(response.status_code, 200, response.text)
        rows = self.db.reports_for_date(local_today())
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["person"], "张三")
        self.assertEqual(rows[0]["outgoing"], 10)

    def test_older_replay_does_not_overwrite(self):
        with mock.patch.object(main_module, "get_settings", return_value=self.settings):
            newer = self.client.post(
                "/api/v1/reports",
                json=self._report(reported_at="2026-12-16T12:00:00+08:00", outgoing=20),
                headers={"Authorization": "Bearer token-a"},
            )
            replay = self.client.post(
                "/api/v1/reports",
                json=self._report(reported_at="2026-12-16T09:00:00+08:00", outgoing=99),
                headers={"Authorization": "Bearer token-a"},
            )
        self.assertEqual(newer.status_code, 200)
        self.assertEqual(replay.status_code, 200)
        self.assertTrue(replay.json()["stale"])
        # Date used by ReportIn validation is local today; use the submitted
        # date in case the clock crosses midnight during the test.
        day = date.fromisoformat(self._report()["date"])
        rows = self.db.reports_for_date(day)
        self.assertEqual(rows[0]["outgoing"], 20)

    def test_oversized_body_rejected(self):
        with mock.patch.object(main_module, "get_settings", return_value=self.settings):
            response = self.client.post(
                "/api/v1/reports",
                content=b'{"person":"' + b"a" * 20000 + b'"}',
                headers={
                    "Authorization": "Bearer token-a",
                    "Content-Type": "application/json",
                },
            )
        self.assertEqual(response.status_code, 413)

    def test_validation_error_does_not_echo_input(self):
        with mock.patch.object(main_module, "get_settings", return_value=self.settings):
            response = self.client.post(
                "/api/v1/reports",
                json={
                    "person": "张三",
                    "date": (local_today() + timedelta(days=5)).isoformat(),
                },
                headers={"Authorization": "Bearer token-a"},
            )
        self.assertEqual(response.status_code, 422)
        self.assertEqual(response.json(), {"ok": False, "error": "invalid request"})

    def test_admin_requires_token_and_allowlist(self):
        with mock.patch.object(main_module, "get_settings", return_value=self.settings):
            no_token = self.client.get("/api/v1/admin/status")
            wrong = self.client.get(
                "/api/v1/admin/status", headers={"X-Admin-Token": "bad"}
            )
            self.assertEqual(no_token.status_code, 401)
            self.assertEqual(wrong.status_code, 401)
            restricted = Settings(
                admin_token="admin-secret", admin_ip_allowlist="10.0.0.1"
            )
            with mock.patch.object(
                main_module, "get_settings", return_value=restricted
            ):
                denied = self.client.get(
                    "/api/v1/admin/status", headers={"X-Admin-Token": "admin-secret"}
                )
            self.assertEqual(denied.status_code, 403)
            ok = self.client.get(
                "/api/v1/admin/status", headers={"X-Admin-Token": "admin-secret"}
            )
        self.assertEqual(ok.status_code, 200)

    def test_security_admin_endpoint_reports_metrics(self):
        with mock.patch.object(main_module, "get_settings", return_value=self.settings):
            response = self.client.get(
                "/api/v1/admin/security", headers={"X-Admin-Token": "admin-secret"}
            )
        self.assertEqual(response.status_code, 200)
        body = response.json()
        self.assertTrue(body["ok"])
        self.assertIsInstance(body["counts"], dict)

    def test_bot_ingest_disabled_by_default(self):
        with mock.patch.object(main_module, "get_settings", return_value=self.settings):
            response = self.client.post(
                "/api/v1/feishu/events", json={"challenge": "x"}
            )
        self.assertEqual(response.status_code, 403)
        self.assertIn("disabled", response.json()["detail"])

    def test_bot_ingest_requires_signature_when_encrypt_key_set(self):
        settings = Settings(
            report_tokens="token-a:张三",
            admin_token="admin-secret",
            feishu_bot_ingest_enabled=True,
            feishu_verification_token="verify-token",
            feishu_bot_chat_id="oc_test",
            feishu_encrypt_key="encrypt-key",
        )
        with mock.patch.object(main_module, "get_settings", return_value=settings):
            response = self.client.post(
                "/api/v1/feishu/events",
                json={"challenge": "x", "token": "verify-token"},
            )
        self.assertEqual(response.status_code, 403)


if __name__ == "__main__":
    unittest.main()
