#!/usr/bin/env python3
"""Idempotent Gitee Release publisher with retries.

Uses only Python stdlib by default; if `requests` is available it is used for
better TLS/proxy behavior, otherwise urllib fallback is used.

Usage:
  python scripts/publish_gitee_release.py --repo klsing/call-pulse \
    --tag v1.9.0 --version 1.9.0 --apk app/build/outputs/apk/release/app-release.apk \
    --asset-name app.apk --notes-file notes.txt
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

try:
    import requests  # type: ignore
except Exception:  # noqa: BLE001
    requests = None


def build_release_payload(tag: str, version: str, notes: str) -> dict:
    return {
        "tag_name": tag,
        "name": f"CallPulse {version}",
        "body": notes,
        "prerelease": False,
        "target_commitish": "master",
    }


def find_release(releases: list[dict], tag: str) -> dict | None:
    for item in releases or []:
        if item.get("tag_name") == tag:
            return item
    return None


def has_asset(release: dict, name: str) -> bool:
    return any(item.get("name") == name for item in (release.get("assets") or []))


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


class GiteeClient:
    def __init__(
        self, repo: str, token: str, retries: int = 6, delay: float = 3.0
    ) -> None:
        self.base = f"https://gitee.com/api/v5/repos/{repo}"
        self.token = token
        self.retries = retries
        self.delay = delay
        self.headers = {"Authorization": f"token {token}"}
        self.session = requests.Session() if requests is not None else None
        self.tag = ""

    def _request(self, method: str, url: str, **kwargs):
        last = None
        extra_headers = kwargs.pop("headers", {})
        timeout = kwargs.pop("timeout", 60)
        merged_headers = {**self.headers, **extra_headers}
        for attempt in range(1, self.retries + 1):
            try:
                if self.session is not None:
                    response = self.session.request(
                        method,
                        url,
                        headers=merged_headers,
                        timeout=timeout,
                        **kwargs,
                    )
                    if response.status_code >= 400:
                        raise RuntimeError(f"HTTP {response.status_code}")
                    return response
                data = kwargs.get("data")
                request_obj = urllib.request.Request(
                    url,
                    data=data,
                    method=method,
                    headers=merged_headers,
                )
                with urllib.request.urlopen(request_obj, timeout=timeout) as response:  # noqa: S310
                    return response
            except Exception as exc:  # noqa: BLE001
                last = exc
                if attempt < self.retries:
                    time.sleep(self.delay * attempt)
        raise RuntimeError(f"Gitee request failed after retries: {type(last).__name__}")

    def list_releases(self) -> list[dict]:
        response = self._request("GET", f"{self.base}/releases?per_page=50")
        if self.session is not None:
            return response.json()
        return json.loads(response.read().decode("utf-8"))

    def create_release(self, payload: dict) -> dict:
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        response = self._request(
            "POST",
            f"{self.base}/releases",
            data=body,
            headers={"Content-Type": "application/json"},
        )
        if self.session is not None:
            return response.json()
        return json.loads(response.read().decode("utf-8"))

    def upload_asset(self, release_id: int, asset_name: str, apk: Path) -> None:
        boundary = "----CallPulse" + os.urandom(16).hex()
        file_bytes = apk.read_bytes()
        head = (
            f"--{boundary}\r\n"
            f'Content-Disposition: form-data; name="file"; filename="{asset_name}"\r\n'
            "Content-Type: application/vnd.android.package-archive\r\n\r\n"
        ).encode("utf-8")
        tail = f"\r\n--{boundary}--\r\n".encode("utf-8")
        body = head + file_bytes + tail
        url = f"{self.base}/releases/{release_id}/attach_files"
        last = None
        for attempt in range(1, self.retries + 1):
            try:
                if self.session is not None:
                    response = self.session.post(
                        url,
                        headers={
                            **self.headers,
                            "Content-Type": f"multipart/form-data; boundary={boundary}",
                        },
                        data=body,
                        timeout=300,
                    )
                    if response.status_code >= 400:
                        raise RuntimeError(f"HTTP {response.status_code}")
                    return
                req = urllib.request.Request(
                    url,
                    data=body,
                    method="POST",
                    headers={
                        **self.headers,
                        "Content-Type": f"multipart/form-data; boundary={boundary}",
                    },
                )
                with urllib.request.urlopen(req, timeout=300) as response:  # noqa: S310
                    if getattr(response, "status", 200) >= 400:
                        raise RuntimeError(f"HTTP {response.status}")
                    return
            except Exception as exc:  # noqa: BLE001
                last = exc
                if self.tag:
                    try:
                        current = find_release(self.list_releases(), self.tag)
                        if current and has_asset(current, asset_name):
                            return
                    except Exception:
                        pass
                if attempt < self.retries:
                    time.sleep(self.delay * attempt)
        raise RuntimeError(
            f"Gitee asset upload failed after retries: {type(last).__name__}"
        )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Publish CallPulse release to Gitee idempotently"
    )
    parser.add_argument("--repo", default="klsing/call-pulse")
    parser.add_argument("--tag", required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--apk", required=True)
    parser.add_argument("--asset-name", required=True)
    parser.add_argument("--notes-file", required=True)
    args = parser.parse_args(argv)

    token = os.environ.get("GITEE_TOKEN", "").strip()
    if not token:
        print("GITEE_TOKEN is required", file=sys.stderr)
        return 2
    apk = Path(args.apk)
    if not apk.is_file():
        print(f"APK not found: {apk}", file=sys.stderr)
        return 2
    notes = Path(args.notes_file).read_text(encoding="utf-8").rstrip("\r\n")
    sha = sha256_file(apk)
    if sha.lower() not in notes.lower():
        notes = f"{notes}\n\nSHA-256: {sha}"

    client = GiteeClient(args.repo, token)
    client.tag = args.tag
    release = find_release(client.list_releases(), args.tag)
    if release is None:
        try:
            release = client.create_release(
                build_release_payload(args.tag, args.version, notes)
            )
        except Exception:
            release = find_release(client.list_releases(), args.tag)
            if release is None:
                raise
    release_id = int(release["id"])
    if not has_asset(release, args.asset_name):
        client.upload_asset(release_id, args.asset_name, apk)
    final = find_release(client.list_releases(), args.tag) or release
    if not has_asset(final, args.asset_name):
        print("Release asset verification failed", file=sys.stderr)
        return 1
    print(f"Release published: tag={args.tag} id={release_id}")
    print(f"Release URL: https://gitee.com/{args.repo}/releases/tag/{args.tag}")
    print(f"Asset: {args.asset_name}")
    print(f"SHA-256: {sha}")
    print(
        f"SBOM: {(Path(__file__).resolve().parents[1] / 'app/build/reports/callpulse-sbom.json')}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
