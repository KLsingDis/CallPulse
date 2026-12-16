#!/usr/bin/env python3
"""Repository / APK security preflight scanner.

Usage:
  python scripts/security_scan.py --root .
  python scripts/security_scan.py --manifest app/build/intermediates/merged_manifests/release/AndroidManifest.xml --apk path/to/app-release.apk

Exit code 0 means no findings; 1 means the release/build gate must stop.
Only Python's standard library is required.
"""

from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
import zipfile
from dataclasses import dataclass
from pathlib import Path
from xml.etree import ElementTree

SENSITIVE_ENV_VARS = (
    "FEISHU_APP_SECRET",
    "FEISHU_VERIFICATION_TOKEN",
    "FEISHU_ENCRYPT_KEY",
    "REPORT_TOKEN",
    "REPORT_TOKENS",
    "ADMIN_TOKEN",
    "GITEE_TOKEN",
    "RELEASE_STORE_PASSWORD",
    "RELEASE_KEY_PASSWORD",
    "TD_CLIENT_SECRET",
    "SECRET_KEY",
    "AUTH_SECRET",
    "JWT_SECRET",
)

SKIP_DIRS = {
    ".git",
    ".gradle",
    ".idea",
    ".venv",
    ".pytest_cache",
    ".ruff_cache",
    "build",
    "data",
    "logs",
    "node_modules",
    "tools",
    "venv",
    "__pycache__",
}

BINARY_SUFFIXES = {
    ".apk",
    ".aab",
    ".class",
    ".db",
    ".dex",
    ".jar",
    ".jks",
    ".jpg",
    ".jpeg",
    ".keystore",
    ".png",
    ".pyc",
    ".so",
    ".sqlite",
    ".ttf",
    ".webp",
    ".zip",
}

PRIVATE_KEY_RE = re.compile(
    rb"-----BEGIN (?:RSA |EC |OPENSSH |DSA |ENCRYPTED )?PRIVATE " + rb"KEY-----"
)
TOKEN_PATTERNS = (
    ("aws-access-key", re.compile(r"\bAKIA[0-9A-Z]{16}\b")),
    ("github-token", re.compile(r"\b(?:ghp|gho|ghu|ghs)_[A-Za-z0-9]{30,}\b")),
    ("github-pat", re.compile(r"\bgithub_pat_[A-Za-z0-9_]{20,}\b")),
    (
        "feishu-webhook",
        re.compile(r"open\.feishu\.cn/open-apis/bot/v2/hook/[A-Za-z0-9-]{8,}"),
    ),
)
ENV_ASSIGN_RE = re.compile(
    r"(?im)^\s*(?:export\s+)?("
    + "|".join(re.escape(name) for name in SENSITIVE_ENV_VARS)
    + r")\s*[:=]\s*(.+?)\s*$"
)
PLACEHOLDER_HINTS = (
    "replace",
    "change-me",
    "your",
    "example",
    "placeholder",
    "test",
    "demo",
    "xxx",
    "token1",
    "token2",
    "生成",
    "你的",
    "姓名",
    "openssl",
    "verification token",
    "token",
    "<",
    "${",
    "...",
)

APK_FORBIDDEN_MARKERS = (
    b"-----BEGIN " + b"PRIVATE KEY-----",
    b"-----BEGIN RSA " + b"PRIVATE KEY-----",
    b"-----BEGIN EC " + b"PRIVATE KEY-----",
    b"FEISHU_APP_SECRET",
    b"tenant_access_token",
    b"open.feishu.cn/open-apis/auth",
)


@dataclass(frozen=True)
class Finding:
    rule: str
    location: str
    detail: str

    def format(self) -> str:
        return f"[{self.rule}] {self.location}: {self.detail}"


def _secret_env_values() -> dict[str, str]:
    values: dict[str, str] = {}
    for name in SENSITIVE_ENV_VARS:
        value = os.environ.get(name, "").strip()
        if len(value) >= 8 and "\n" not in value:
            values[name] = value
    return values


def _is_placeholder(value: str) -> bool:
    cleaned = value.strip().strip("\"'").strip()
    if not cleaned:
        return True
    lowered = cleaned.lower()
    if any(hint in lowered for hint in PLACEHOLDER_HINTS):
        return True
    if any(ch in cleaned for ch in (" ", "，", "：", "（", "）")):
        return True
    if cleaned.startswith(("#", "$", "(", "[", "{")):
        return True
    if set(cleaned) <= {".", "…"}:
        return True
    return False


def _looks_like_test_file(rel_path: str) -> bool:
    normalized = rel_path.replace("\\", "/").lower()
    if "/tests/" in f"/{normalized}" or "/test/" in f"/{normalized}":
        return True
    name = normalized.rsplit("/", 1)[-1]
    return (
        name.startswith("test_") or name.endswith("test.py") or name.endswith("test.kt")
    )


def iter_repo_files(root: Path) -> list[Path]:
    try:
        result = subprocess.run(
            ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
            cwd=root,
            capture_output=True,
            check=True,
            timeout=30,
        )
        entries = [item for item in result.stdout.decode("utf-8").split("\0") if item]
        return [root / entry for entry in entries if (root / entry).is_file()]
    except Exception:
        files: list[Path] = []
        for current, dirs, names in os.walk(root):
            dirs[:] = [d for d in dirs if d not in SKIP_DIRS]
            for name in names:
                path = Path(current) / name
                if name in {".env", "local.properties"}:
                    continue
                files.append(path)
        return files


def scan_text(rel_path: str, text: str) -> list[Finding]:
    findings: list[Finding] = []
    for line_no, line in enumerate(text.splitlines(), start=1):
        for name, pattern in TOKEN_PATTERNS:
            if pattern.search(line):
                findings.append(
                    Finding(
                        name, f"{rel_path}:{line_no}", "hardcoded credential pattern"
                    )
                )
        if _looks_like_test_file(rel_path):
            continue
        match = ENV_ASSIGN_RE.search(line)
        if not match:
            continue
        name, value = match.group(1), match.group(2)
        if _is_placeholder(value):
            continue
        findings.append(
            Finding(
                "secret-assignment",
                f"{rel_path}:{line_no}",
                f"{name} has a non-placeholder value",
            )
        )
    if PRIVATE_KEY_RE.search(text.encode("utf-8", errors="ignore")):
        findings.append(Finding("private-key", rel_path, "private key material found"))
    return findings


def scan_repo(root: Path) -> list[Finding]:
    findings: list[Finding] = []
    env_values = _secret_env_values()
    for path in iter_repo_files(root):
        if any(part in SKIP_DIRS for part in path.parts):
            continue
        if path.suffix.lower() in BINARY_SUFFIXES:
            continue
        try:
            rel_path = path.relative_to(root).as_posix()
        except ValueError:
            rel_path = str(path)
        if rel_path in {"scripts/security_scan.py"} or rel_path.startswith(
            "scripts/tests/"
        ):
            continue
        try:
            data = path.read_bytes()
        except OSError:
            continue
        if b"\x00" in data[:2048]:
            continue
        text = data.decode("utf-8", errors="replace")
        findings.extend(scan_text(rel_path, text))
        for env_name, env_value in env_values.items():
            if env_value in text:
                findings.append(
                    Finding(
                        "env-secret-leak",
                        rel_path,
                        f"value of environment variable {env_name} appears in repository file",
                    )
                )
    return findings


def scan_manifest(manifest_path: Path) -> list[Finding]:
    findings: list[Finding] = []
    try:
        tree = ElementTree.parse(manifest_path)
    except Exception as exc:  # noqa: BLE001
        return [
            Finding(
                "manifest-parse",
                str(manifest_path),
                f"cannot parse XML manifest: {exc}",
            )
        ]
    android = "{http://schemas.android.com/apk/res/android}"
    application = tree.getroot().find("application")
    if application is None:
        return [
            Finding(
                "manifest-parse", str(manifest_path), "missing <application> element"
            )
        ]
    checks = (
        ("allowBackup", "false", "allowBackup must be false"),
        ("usesCleartextTraffic", "false", "usesCleartextTraffic must be false"),
    )
    for attr, expected, message in checks:
        actual = application.get(f"{android}{attr}")
        if (actual or "").lower() != expected:
            findings.append(
                Finding(
                    "manifest-hardening",
                    str(manifest_path),
                    f"{message} (got {actual!r})",
                )
            )
    if (application.get(f"{android}debuggable") or "").lower() == "true":
        findings.append(
            Finding(
                "manifest-hardening", str(manifest_path), "debuggable must not be true"
            )
        )
    return findings


def scan_apk(apk_path: Path) -> list[Finding]:
    findings: list[Finding] = []
    if not apk_path.is_file():
        return [Finding("apk-missing", str(apk_path), "APK file does not exist")]
    env_values = _secret_env_values()
    try:
        with zipfile.ZipFile(apk_path) as archive:
            for info in archive.infolist():
                if info.is_dir():
                    continue
                name = info.filename
                if name.endswith((".env", ".keystore", ".jks", ".pem")):
                    findings.append(
                        Finding(
                            "apk-unexpected-file",
                            f"{apk_path}:{name}",
                            "secret-like file packaged in APK",
                        )
                    )
                    continue
                if info.file_size > 50 * 1024 * 1024:
                    continue
                data = archive.read(info)
                for marker in APK_FORBIDDEN_MARKERS:
                    if marker in data:
                        findings.append(
                            Finding(
                                "apk-secret-marker",
                                f"{apk_path}:{name}",
                                f"forbidden marker {marker.decode('ascii', errors='replace')} found",
                            )
                        )
                for env_name, env_value in env_values.items():
                    if env_value.encode("utf-8") in data:
                        findings.append(
                            Finding(
                                "apk-env-secret-leak",
                                f"{apk_path}:{name}",
                                f"value of environment variable {env_name} appears in APK",
                            )
                        )
    except zipfile.BadZipFile as exc:
        findings.append(
            Finding("apk-invalid", str(apk_path), f"not a valid APK/zip: {exc}")
        )
    return findings


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="CallPulse security preflight scanner")
    parser.add_argument("--root", default=".", help="repository root to scan")
    parser.add_argument(
        "--manifest", default="", help="merged AndroidManifest.xml to verify"
    )
    parser.add_argument("--apk", default="", help="APK file to scan")
    args = parser.parse_args(argv)

    findings: list[Finding] = []
    root = Path(args.root).resolve()
    if root.exists():
        findings.extend(scan_repo(root))
    if args.manifest:
        findings.extend(scan_manifest(Path(args.manifest)))
    if args.apk:
        findings.extend(scan_apk(Path(args.apk)))

    if findings:
        print(f"Security scan FAILED with {len(findings)} finding(s):", file=sys.stderr)
        for finding in findings:
            print(f"  - {finding.format()}", file=sys.stderr)
        return 1
    print("Security scan passed.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
