"""Manually flush the write queue (useful before the scheduler is enabled)."""

from __future__ import annotations

from app import create_app
from app.services.writer import flush_once


def main() -> None:
    app = create_app({"ENABLE_SCHEDULER": False})
    with app.app_context():
        print(flush_once(app))


if __name__ == "__main__":
    main()
