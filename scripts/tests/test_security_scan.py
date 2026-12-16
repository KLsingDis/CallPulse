from __future__ import annotations

import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import security_scan  # noqa: E402


class SecurityScanTests(unittest.TestCase):
    def test_repo_scan_detects_private_key_and_env_secret(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            private_key = "-----BEGIN ".join(["", "PRIVATE KEY-----\nabc\n"])
            (root / "leak.txt").write_text(
                private_key + "ADMIN_TOKEN=abcdef1234567890\n",
                encoding="utf-8",
            )
            findings = security_scan.scan_repo(root)
        rules = {finding.rule for finding in findings}
        self.assertIn("private-key", rules)
        self.assertIn("secret-assignment", rules)

    def test_placeholder_env_example_is_clean(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / ".env.example").write_text(
                "REPORT_TOKEN=replace-with-a-random-token\nADMIN_TOKEN=\nFEISHU_APP_SECRET=你的密钥\n",
                encoding="utf-8",
            )
            findings = security_scan.scan_repo(root)
        self.assertEqual(findings, [])

    def test_manifest_hardening_checks(self):
        good = (
            '<manifest xmlns:android="http://schemas.android.com/apk/res/android">'
            '<application android:allowBackup="false" android:usesCleartextTraffic="false"/>'
            "</manifest>"
        )
        bad = (
            '<manifest xmlns:android="http://schemas.android.com/apk/res/android">'
            '<application android:allowBackup="true" android:usesCleartextTraffic="true" '
            'android:debuggable="true"/>'
            "</manifest>"
        )
        with tempfile.TemporaryDirectory() as tmp:
            good_path = Path(tmp) / "good.xml"
            good_path.write_text(good, encoding="utf-8")
            bad_path = Path(tmp) / "bad.xml"
            bad_path.write_text(bad, encoding="utf-8")
            self.assertEqual(security_scan.scan_manifest(good_path), [])
            bad_findings = security_scan.scan_manifest(bad_path)
            self.assertGreaterEqual(len(bad_findings), 3)

    def test_apk_scan_detects_packaged_secret_marker(self):
        with tempfile.TemporaryDirectory() as tmp:
            apk = Path(tmp) / "app.apk"
            with zipfile.ZipFile(apk, "w") as archive:
                archive.writestr("classes.dex", b"normal bytes")
                archive.writestr("assets/config.txt", b"FEISHU_APP_SECRET")
            findings = security_scan.scan_apk(apk)
        self.assertTrue(
            any(finding.rule == "apk-secret-marker" for finding in findings)
        )

    def test_env_value_leak_is_detected(self):
        import os
        from unittest import mock

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "file.txt").write_text(
                "token=super-real-value-12345", encoding="utf-8"
            )
            with mock.patch.dict(os.environ, {"ADMIN_TOKEN": "super-real-value-12345"}):
                findings = security_scan.scan_repo(root)
        self.assertTrue(any(finding.rule == "env-secret-leak" for finding in findings))


if __name__ == "__main__":
    unittest.main()
