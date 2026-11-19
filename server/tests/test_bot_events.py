from __future__ import annotations

import json
import unittest
from datetime import date

from app.bot_events import (
    BotEventIgnored,
    BotEventInvalid,
    parse_bot_event,
    url_verification_challenge,
)
from app.config import Settings
from app.models import local_today


def _body(
    *,
    sender_type: str = "bot",
    chat_id: str = "oc_test",
    text: str | None = None,
    token: str = "verify-token",
    message_type: str = "text",
    message_id: str = "om_test",
) -> dict:
    if text is None:
        payload = {
            "person": "吴海娟",
            "date": local_today().isoformat(),
            "outgoing": 57,
            "incoming": 3,
            "device_id": "test-device",
            "app_version": "1.3.0",
            "reported_at": "2026-11-04T18:30:00+08:00",
        }
        text = "[callpulse] " + json.dumps(payload, ensure_ascii=False)
    return {
        "schema": "2.0",
        "header": {
            "event_id": "evt_test",
            "event_type": "im.message.receive_v1",
            "token": token,
            "app_id": "cli_test",
        },
        "event": {
            "sender": {"sender_type": sender_type},
            "message": {
                "message_id": message_id,
                "chat_id": chat_id,
                "chat_type": "group",
                "message_type": message_type,
                "content": json.dumps({"text": text}, ensure_ascii=False),
            },
        },
    }


class BotEventTests(unittest.TestCase):
    def settings(self, **kwargs) -> Settings:
        values = {
            "report_token": "x",
            "feishu_verification_token": "verify-token",
            "feishu_bot_chat_id": "oc_test",
            "feishu_bot_prefix": "[callpulse]",
        }
        values.update(kwargs)
        return Settings(**values)

    def test_url_verification(self):
        body = {"type": "url_verification", "challenge": "abc", "token": "verify-token"}
        self.assertEqual(url_verification_challenge(body, self.settings()), "abc")

    def test_url_verification_bad_token(self):
        body = {"type": "url_verification", "challenge": "abc", "token": "wrong"}
        with self.assertRaises(BotEventInvalid):
            url_verification_challenge(body, self.settings())

    def test_parse_bot_message(self):
        parsed = parse_bot_event(_body(), self.settings())
        self.assertEqual(parsed.report.person, "吴海娟")
        self.assertEqual(parsed.report.outgoing, 57)
        self.assertEqual(parsed.message_id, "om_test")

    def test_ignore_user_message_by_default(self):
        with self.assertRaises(BotEventIgnored):
            parse_bot_event(_body(sender_type="user"), self.settings())

    def test_allow_user_message_for_manual_testing(self):
        parsed = parse_bot_event(
            _body(sender_type="user"),
            self.settings(feishu_bot_allow_user=True),
        )
        self.assertEqual(parsed.report.outgoing, 57)

    def test_ignore_other_chat(self):
        with self.assertRaises(BotEventIgnored):
            parse_bot_event(_body(chat_id="oc_other"), self.settings())

    def test_ignore_non_text_message(self):
        with self.assertRaises(BotEventIgnored):
            parse_bot_event(_body(message_type="image"), self.settings())

    def test_ignore_wrong_prefix(self):
        with self.assertRaises(BotEventIgnored):
            parse_bot_event(_body(text="hello"), self.settings())

    def test_invalid_payload(self):
        with self.assertRaises(BotEventInvalid):
            parse_bot_event(_body(text="[callpulse] not-json"), self.settings())

    def test_encrypted_event_rejected(self):
        with self.assertRaises(BotEventInvalid):
            parse_bot_event({"encrypt": "xxx"}, self.settings())


if __name__ == "__main__":
    unittest.main()
