"""Dev entrypoint. Production uses gunicorn: `app:create_app()`."""

from __future__ import annotations

import os

from app import create_app

app = create_app({"ENABLE_SCHEDULER": True})

if __name__ == "__main__":
    app.run(
        host=os.environ.get("HOST", "127.0.0.1"),
        port=int(os.environ.get("PORT", "8010")),
        debug=False,
    )
