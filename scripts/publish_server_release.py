#!/usr/bin/env python3
"""Upload a signed CallPulse APK to the SaaS server and update callpulse_app_update.

Usage:
    python scripts/publish_server_release.py \
        --host peidanzs \
        --version 2.3.0 \
        --version-code 19 \
        --apk app/build/outputs/apk/release/app-release.apk \
        --notes "更新说明"
"""
from __future__ import annotations

import argparse
import hashlib
import json
import subprocess
import sys
from pathlib import Path


def sha256_of(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def run(cmd: list[str], *, input_text: str | None = None) -> None:
    proc = subprocess.run(cmd, input=input_text, text=True, encoding="utf-8")
    if proc.returncode != 0:
        raise SystemExit(f"Command failed ({proc.returncode}): {' '.join(cmd)}")


def main() -> None:
    parser = argparse.ArgumentParser(description="Publish CallPulse APK to self-hosted SaaS server")
    parser.add_argument("--host", default="peidanzs", help="SSH host alias (default: peidanzs)")
    parser.add_argument("--remote-dir", default="/var/www/callpulse", help="Remote static APK dir")
    parser.add_argument("--app-dir", default="/home/ubuntu/peidanzs/current", help="Remote SaaS dir")
    parser.add_argument(
        "--python", default="/home/ubuntu/peidanzs/.venv/bin/python", help="Remote venv python"
    )
    parser.add_argument(
        "--public-base",
        default="https://www.jzpd.cloud/downloads/callpulse",
        help="Public HTTPS base URL for APK downloads",
    )
    parser.add_argument("--version", required=True, help="Version name, e.g. 2.3.0")
    parser.add_argument("--version-code", required=True, type=int, help="Integer versionCode")
    parser.add_argument("--apk", required=True, help="Path to signed release APK")
    parser.add_argument("--notes", default="", help="Release notes shown in app update dialog")
    parser.add_argument(
        "--min-version", default="", help="Optional min_version (blank keeps existing server value)"
    )
    parser.add_argument(
        "--min-version-code",
        type=int,
        default=0,
        help="Optional min_version_code (0 keeps existing server value)",
    )
    args = parser.parse_args()

    apk_path = Path(args.apk).resolve()
    if not apk_path.is_file():
        raise SystemExit(f"APK not found: {apk_path}")

    digest = sha256_of(apk_path)
    versioned_name = f"callpulse-v{args.version}.apk"
    remote_versioned = f"{args.remote_dir.rstrip('/')}/{versioned_name}"
    remote_latest = f"{args.remote_dir.rstrip('/')}/callpulse-latest.apk"
    download_url = f"{args.public_base.rstrip('/')}/callpulse-latest.apk"

    # 1. Upload versioned APK and atomically point callpulse-latest.apk to it
    run(["scp", "-o", "BatchMode=yes", str(apk_path), f"{args.host}:{remote_versioned}"])
    run(
        [
            "ssh",
            "-o",
            "BatchMode=yes",
            args.host,
            f"chmod 644 {remote_versioned} && cp -f {remote_versioned} {remote_latest}",
        ]
    )

    # 2. Update SystemConfig(key="callpulse_app_update") on the server
    payload = {
        "latest_version": args.version,
        "latest_version_code": args.version_code,
        "download_url": download_url,
        "apk_sha256": digest,
        "release_notes": args.notes.strip() or f"CallPulse {args.version}",
        "min_version": args.min_version.strip(),
        "min_version_code": args.min_version_code,
    }
    remote_py = f"""
import json, sys
sys.path.insert(0, {args.app_dir!r})
from core.database import session_scope
from core.activity_service import get_callpulse_app_update_config, save_callpulse_app_update_config

incoming = json.loads({json.dumps(payload, ensure_ascii=False)!r})
with session_scope() as s:
    cfg = get_callpulse_app_update_config(s)
    cfg["latest_version"] = incoming["latest_version"]
    cfg["latest_version_code"] = incoming["latest_version_code"]
    cfg["download_url"] = incoming["download_url"]
    cfg["apk_sha256"] = incoming["apk_sha256"]
    cfg["release_notes"] = incoming["release_notes"]
    if incoming["min_version"]:
        cfg["min_version"] = incoming["min_version"]
    if incoming["min_version_code"] > 0:
        cfg["min_version_code"] = incoming["min_version_code"]
    saved = save_callpulse_app_update_config(s, cfg, updated_by="release-script")
    print("UPDATED_SERVER_CONFIG:", json.dumps(saved, ensure_ascii=False))
"""
    run(
        [
            "ssh",
            "-o",
            "BatchMode=yes",
            args.host,
            f"cd {args.app_dir} && {args.python} -",
        ],
        input_text=remote_py,
    )
    print(f"Server publish done: {download_url}")
    print(f"Versioned backup: {args.public_base.rstrip('/')}/{versioned_name}")
    print(f"SHA-256: {digest}")


if __name__ == "__main__":
    main()
