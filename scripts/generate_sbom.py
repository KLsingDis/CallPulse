#!/usr/bin/env python3
"""Generate a lightweight CycloneDX-shaped SBOM from version manifests.

This covers direct dependencies declared in:
- gradle/libs.versions.toml
- server/requirements.txt
- server/team-upload/requirements*.txt

It intentionally uses only the Python standard library.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
import tomllib
from datetime import datetime, timezone
from pathlib import Path

_REQ_RE = re.compile(
    r"^\s*([A-Za-z0-9_.-]+)\s*(?:\[[^\]]+\])?\s*(?:==|>=|<=|~=)\s*([^\s;]+)"
)


def collect_gradle(root: Path) -> list[dict[str, str]]:
    path = root / "gradle" / "libs.versions.toml"
    if not path.is_file():
        return []
    data = tomllib.loads(path.read_text(encoding="utf-8"))
    versions = data.get("versions", {})
    libraries = data.get("libraries", {})
    components: list[dict[str, str]] = []
    for alias, entry in sorted(libraries.items()):
        if isinstance(entry, str):
            module = entry
            version = ""
        elif isinstance(entry, dict):
            module = str(entry.get("module") or entry.get("group") or alias)
            if "version" in entry:
                raw_version = entry["version"]
                if isinstance(raw_version, dict):
                    ref = raw_version.get("ref")
                    version = str(versions.get(ref, "")) if ref else ""
                else:
                    version = str(raw_version)
            elif "version.ref" in entry:
                version = str(versions.get(entry["version.ref"], ""))
            else:
                version = ""
        else:
            continue
        components.append(
            {
                "type": "library",
                "name": module,
                "version": version,
                "properties": [{"name": "ecosystem", "value": "maven"}],
            }
        )
    return components


def collect_requirements(root: Path) -> list[dict[str, str]]:
    files = [
        root / "server" / "requirements.txt",
        root / "server" / "team-upload" / "requirements.txt",
        root / "server" / "team-upload" / "requirements-dev.txt",
    ]
    seen: set[tuple[str, str]] = set()
    components: list[dict[str, str]] = []
    for path in files:
        if not path.is_file():
            continue
        for line in path.read_text(encoding="utf-8").splitlines():
            if line.strip().startswith("#"):
                continue
            match = _REQ_RE.match(line)
            if not match:
                continue
            name, version = match.group(1).lower(), match.group(2)
            key = (name, version)
            if key in seen:
                continue
            seen.add(key)
            components.append(
                {
                    "type": "library",
                    "name": name,
                    "version": version,
                    "properties": [{"name": "ecosystem", "value": "pypi"}],
                }
            )
    return components


def build_sbom(root: Path) -> dict:
    components = collect_gradle(root) + collect_requirements(root)
    components.sort(
        key=lambda item: (item["properties"][0]["value"], item["name"], item["version"])
    )
    return {
        "bomFormat": "CycloneDX",
        "specVersion": "1.4",
        "version": 1,
        "metadata": {
            "timestamp": datetime.now(timezone.utc).isoformat(timespec="seconds"),
            "component": {"type": "application", "name": "call-pulse"},
        },
        "components": components,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Generate CallPulse SBOM JSON")
    parser.add_argument("--root", default=".")
    parser.add_argument("--output", default="", help="write to file instead of stdout")
    args = parser.parse_args(argv)
    sbom = build_sbom(Path(args.root).resolve())
    text = json.dumps(sbom, ensure_ascii=False, indent=2) + "\n"
    if args.output:
        Path(args.output).write_text(text, encoding="utf-8")
        print(f"Wrote {len(sbom['components'])} components to {args.output}")
    else:
        sys.stdout.write(text)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
