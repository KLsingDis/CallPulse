from __future__ import annotations

import hashlib
import tempfile
import unittest
from datetime import date, datetime, timezone
from pathlib import Path
from unittest import mock

from fastapi import FastAPI, HTTPException
from fastapi.testclient import TestClient

from app import main as main_module
from app.bot_events import BotEventInvalid, parse_bot_event, verify_event_signature
from app.config import Settings
from app.db import Database
from app.models import ReportIn
from app.security import RateLimiter, RequestGuardMiddleware


class TokenBindingTests(unittest.TestCase):
    def test_parse_bindings(self):
        settings = Settings(report_tokens=" tokA:张三 , tokB : 李四 ,bad ,:x,y:")
        self.assertEqual(
            settings.report_token_bindings, {"tokA": "张三", "tokB": "李四"}
        )
        self.assertTrue(settings.write_auth_configured)
        self.assertFalse(Settings().write_auth_configured)

    def test_bound_token_derives_person_and_blocks_shared_token(self):
        settings = Settings(report_token="shared", report_tokens="tokA:张三")
        with mock.patch.object(main_module, "get_settings", return_value=settings):
            identity = main_module._resolve_identity(None, "tokA")
            self.assertEqual(identity.person, "张三")
            with self.assertRaises(HTTPException):
                main_module._resolve_identity("Bearer shared", None)

    def test_shared_token_allowed_when_explicit(self):
        settings = Settings(
            report_token="shared",
            report_tokens="tokA:张三",
            allow_shared_report_token=True,
        )
        with mock.patch.object(main_module, "get_settings", return_value=settings):
            identity = main_module._resolve_identity("Bearer shared", None)
        self.assertIsNone(identity.person)

    def test_missing_token_rejected(self):
        settings = Settings(report_token="shared")
        with mock.patch.object(main_module, "get_settings", return_value=settings):
            with self.assertRaises(HTTPException) as ctx:
                main_module._resolve_identity(None, "wrong")
        self.assertEqual(ctx.exception.status_code, 401)


class BotEventSecurityTests(unittest.TestCase):
    def _body(self, token: str = "verify-token") -> dict:
        return {
            "schema": "2.0",
            "header": {
                "event_type": "im.message.receive_v1",
                "token": token,
            },
            "event": {
                "sender": {"sender_type": "bot"},
                "message": {
                    "message_id": "om_1",
                    "chat_id": "oc_test",
                    "message_type": "text",
                    "content": '{"text":"[callpulse] {\\"person\\":\\"张三\\",\\"date\\":\\"2026-11-03\\",\\"outgoing\\":1}"}',
                },
            },
        }

    def test_missing_verification_token_fails_closed(self):
        settings = Settings(
            report_token="x",
            feishu_bot_chat_id="oc_test",
            feishu_bot_prefix="[callpulse]",
        )
        with self.assertRaises(BotEventInvalid):
            parse_bot_event(self._body(token=""), settings)

    def test_missing_chat_id_fails_closed(self):
        settings = Settings(
            report_token="x",
            feishu_verification_token="verify-token",
            feishu_bot_prefix="[callpulse]",
        )
        with self.assertRaises(BotEventInvalid):
            parse_bot_event(self._body(), settings)

    def test_signature_verification(self):
        settings = Settings(report_token="x", feishu_encrypt_key="secret")
        timestamp = "1700000000"
        nonce = "abc"
        body = b'{"hello":"world"}'
        expected = hashlib.sha256(
            timestamp.encode() + nonce.encode() + b"secret" + body
        ).hexdigest()
        headers = {
            "X-Lark-Request-Timestamp": timestamp,
            "X-Lark-Request-Nonce": nonce,
            "X-Lark-Signature": expected,
        }
        verify_event_signature(headers, body, settings)
        with self.assertRaises(BotEventInvalid):
            verify_event_signature(
                {**headers, "X-Lark-Signature": "bad"}, body, settings
            )
        with self.assertRaises(BotEventInvalid):
            verify_event_signature({}, body, settings)


class StaleReportTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.db = Database(str(Path(self.tmp.name) / "test.db"))
        self.db.init()

    def tearDown(self):
        self.tmp.cleanup()

    def test_older_report_does_not_overwrite(self):
        day = date(2026, 11, 3)
        newer = ReportIn(
            person="张三",
            date=day,
            outgoing=10,
            reported_at=datetime(2026, 11, 3, 10, 0, tzinfo=timezone.utc),
        )
        self.assertTrue(self.db.upsert_report(newer))
        older = ReportIn(
            person="张三",
            date=day,
            outgoing=99,
            reported_at=datetime(2026, 11, 3, 9, 0, tzinfo=timezone.utc),
        )
        self.assertFalse(self.db.upsert_report(older))
        rows = self.db.reports_for_date(day)
        self.assertEqual(rows[0]["outgoing"], 10)
        self.assertEqual(self.db.recent_audit(), [])


class RateLimiterTests(unittest.TestCase):
    def test_bucket_blocks_and_refills(self):
        now = [0.0]
        limiter = RateLimiter(per_minute=60, burst=2, clock=lambda: now[0])
        self.assertTrue(limiter.allow("k"))
        self.assertTrue(limiter.allow("k"))
        self.assertFalse(limiter.allow("k"))
        now[0] += 1.0
        self.assertTrue(limiter.allow("k"))


class RequestGuardTests(unittest.TestCase):
    def setUp(self):
        app = FastAPI()

        @app.post("/echo")
        async def echo(payload: dict):
            return payload

        app.add_middleware(
            RequestGuardMiddleware,
            max_body_bytes=32,
            limiter=RateLimiter(per_minute=60, burst=2),
        )
        self.client = TestClient(app)

    def test_rejects_oversized_body(self):
        response = self.client.post("/echo", json={"x": "a" * 64})
        self.assertEqual(response.status_code, 413)

    def test_rejects_excess_requests(self):
        self.assertEqual(self.client.post("/echo", json={"x": 1}).status_code, 200)
        self.assertEqual(self.client.post("/echo", json={"x": 1}).status_code, 200)
        response = self.client.post("/echo", json={"x": 1})
        self.assertEqual(response.status_code, 429)
        self.assertIn("retry-after", response.headers)


if __name__ == "__main__":
    unittest.main()
