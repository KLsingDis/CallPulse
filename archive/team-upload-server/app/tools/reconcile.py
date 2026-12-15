"""Rebuild doc_cursor next_row from the sheet tail."""

from __future__ import annotations

from app import create_app
from app.services.reconcile import reconcile_all


def main() -> None:
    app = create_app({"ENABLE_SCHEDULER": False})
    with app.app_context():
        result = reconcile_all(app)
        for row in result["details"]:
            print(row)
        print(f"reconciled {result['sheets']} sheets")


if __name__ == "__main__":
    main()
