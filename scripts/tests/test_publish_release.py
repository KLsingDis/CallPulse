from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import publish_gitee_release as publish  # noqa: E402


class PublishReleaseTests(unittest.TestCase):
    def test_release_payload_shape(self):
        payload = publish.build_release_payload("v2.0.0", "2.0.0", "notes")
        self.assertEqual(payload["tag_name"], "v2.0.0")
        self.assertEqual(payload["name"], "CallPulse 2.0.0")
        self.assertEqual(payload["body"], "notes")
        self.assertEqual(payload["target_commitish"], "master")

    def test_find_release_and_asset(self):
        releases = [
            {"id": 1, "tag_name": "v1.0.0", "assets": []},
            {"id": 2, "tag_name": "v2.0.0", "assets": [{"name": "app.apk"}]},
        ]
        found = publish.find_release(releases, "v2.0.0")
        self.assertEqual(found["id"], 2)
        self.assertTrue(publish.has_asset(found, "app.apk"))
        self.assertFalse(publish.has_asset(found, "other.apk"))
        self.assertIsNone(publish.find_release(releases, "v9.0.0"))


if __name__ == "__main__":
    unittest.main()
