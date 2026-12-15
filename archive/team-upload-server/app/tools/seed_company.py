"""Register or update a company configuration.

Usage:
  python -m app.tools.seed_company \
    --id A --name "A公司" \
    --file-id "300000000$AAAA" \
    --detail-sheet-id "BB08J2" \
    --doc-url "https://docs.qq.com/sheet/XXXX" \
    --slots "12:00,17:50"
"""

from __future__ import annotations

import argparse

from app import create_app
from app.db import execute, query_one
from app.utils import now_iso


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--id", required=True)
    parser.add_argument("--name", required=True)
    parser.add_argument("--file-id", required=True)
    parser.add_argument("--detail-sheet-id", required=True)
    parser.add_argument("--detail-title", default="明细")
    parser.add_argument("--daily-prefix", default="日汇总-")
    parser.add_argument("--doc-url", default="")
    parser.add_argument("--slots", default="12:00,17:50")
    parser.add_argument("--invite-code", default="")
    args = parser.parse_args()

    app = create_app({"ENABLE_SCHEDULER": False})
    with app.app_context():
        now = now_iso(app.config["TZ"])
        execute(
            """
            INSERT INTO companies(
                id, name, file_id, doc_url, detail_sheet_id, detail_sheet_title,
                daily_prefix, configured_slots, invite_code, enabled, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?)
            ON CONFLICT(id) DO UPDATE SET
                name = excluded.name,
                file_id = excluded.file_id,
                doc_url = excluded.doc_url,
                detail_sheet_id = excluded.detail_sheet_id,
                detail_sheet_title = excluded.detail_sheet_title,
                daily_prefix = excluded.daily_prefix,
                configured_slots = excluded.configured_slots,
                invite_code = excluded.invite_code,
                enabled = 1
            """,
            (
                args.id.upper(), args.name, args.file_id, args.doc_url,
                args.detail_sheet_id, args.detail_title, args.daily_prefix,
                args.slots, args.invite_code or None, now,
            ),
        )
        row = query_one("SELECT * FROM companies WHERE id = ?", (args.id.upper(),))
        print(row)


if __name__ == "__main__":
    main()
