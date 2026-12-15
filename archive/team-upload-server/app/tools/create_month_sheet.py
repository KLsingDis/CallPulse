"""Create/verify the monthly `日汇总-YYYY-MM` sheet for all companies."""

from __future__ import annotations

import argparse

from app import create_app
from app.services.sheets import ensure_month_for_all


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--month", help="YYYY-MM, default current month")
    args = parser.parse_args()

    app = create_app({"ENABLE_SCHEDULER": False})
    with app.app_context():
        result = ensure_month_for_all(app, args.month)
        print(result)


if __name__ == "__main__":
    main()
