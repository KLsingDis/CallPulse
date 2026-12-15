"""Create/upgrade the SQLite schema."""

from __future__ import annotations

from app import create_app
from app.db import init_db


def main() -> None:
    app = create_app({"ENABLE_SCHEDULER": False})
    init_db(app)
    print(f"schema ready: {app.config['DB_PATH']}")


if __name__ == "__main__":
    main()
