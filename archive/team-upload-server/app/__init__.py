"""CallPulse API application factory."""

from __future__ import annotations

import logging
from pathlib import Path

from flask import Flask, jsonify
from werkzeug.exceptions import HTTPException

from . import db
from .config import Config
from .errors import ApiError


def create_app(overrides: dict | None = None) -> Flask:
    app = Flask(__name__)
    app.config.from_object(Config)
    if overrides:
        app.config.update(overrides)

    Path(app.config["DATA_DIR"]).mkdir(parents=True, exist_ok=True)
    Path(app.config["LOG_DIR"]).mkdir(parents=True, exist_ok=True)
    db.init_app(app)
    db.init_db(app)

    from .routes import device, health, oauth, uploads

    app.register_blueprint(device.bp, url_prefix="/api/v1")
    app.register_blueprint(uploads.bp, url_prefix="/api/v1")
    app.register_blueprint(health.bp, url_prefix="/api/v1")
    app.register_blueprint(oauth.bp, url_prefix="/api/v1")

    @app.errorhandler(ApiError)
    def handle_api_error(exc: ApiError):
        return exc.to_response()

    @app.errorhandler(HTTPException)
    def handle_http_error(exc: HTTPException):
        return (
            jsonify(
                {
                    "ok": False,
                    "error": {
                        "code": exc.name.upper().replace(" ", "_"),
                        "message": exc.description,
                    },
                }
            ),
            exc.code,
        )

    @app.errorhandler(Exception)
    def handle_unexpected(exc: Exception):
        if app.config.get("TESTING"):
            raise exc
        app.logger.exception("unhandled error: %s", exc)
        return (
            jsonify(
                {
                    "ok": False,
                    "error": {"code": "INTERNAL_ERROR", "message": "鏈嶅姟绔紓甯革紝璇风◢鍚庨噸璇?},
                }
            ),
            500,
        )

    if app.config.get("ENABLE_SCHEDULER") and not app.config.get("TESTING"):
        from .jobs import start_scheduler

        start_scheduler(app)

    return app


def create_logger() -> logging.Logger:
    logger = logging.getLogger("callpulse")
    if not logger.handlers:
        handler = logging.StreamHandler()
        handler.setFormatter(
            logging.Formatter("%(asctime)s %(levelname)s %(name)s %(message)s")
        )
        logger.addHandler(handler)
        logger.setLevel(logging.INFO)
    return logger
