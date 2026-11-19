"""APScheduler jobs. One process only (gunicorn -w 1)."""

from __future__ import annotations

import logging
from datetime import timedelta

from apscheduler.schedulers.background import BackgroundScheduler

from .services.reconcile import reconcile_all
from .services.rollup import rollup_day
from .services.sheets import ensure_month_for_all
from .services.tencent_docs import TokenStore, make_client
from .services.writer import flush_once
from .utils import today_str, tz_now

log = logging.getLogger("callpulse.jobs")


def _wrap(app, name, fn):
    def runner():
        with app.app_context():
            try:
                result = fn(app)
                if result is not None:
                    log.info("%s: %s", name, result)
            except Exception as exc:
                log.exception("%s failed: %s", name, exc)

    return runner


def _flush(app):
    return flush_once(app)


def _daily_rollup(app):
    date = today_str(app.config["TZ"])
    return {"date": date, "employees": rollup_day(app, date)}


def _monthly_sheets(app):
    return ensure_month_for_all(app)


def _refresh_token(app):
    store = TokenStore(app.config["TOKEN_FILE"])
    days = store.days_left()
    if days is not None and days >= 5:
        return {"skipped": True, "daysLeft": days}
    make_client(app.config).refresh()
    return {"refreshed": True, "daysLeft": TokenStore(app.config["TOKEN_FILE"]).days_left()}


def _reconcile(app):
    return reconcile_all(app)


def start_scheduler(app) -> BackgroundScheduler:
    existing = app.extensions.get("scheduler")
    if existing and existing.running:
        return existing

    scheduler = BackgroundScheduler(
        timezone=app.config["TZ"], daemon=True, job_defaults={"coalesce": True, "max_instances": 1}
    )
    scheduler.add_job(
        _wrap(app, "flush", _flush),
        "interval",
        seconds=int(app.config["WRITE_FLUSH_SECONDS"]),
        id="flush",
        next_run_time=tz_now(app.config["TZ"]) + timedelta(seconds=5),
    )
    scheduler.add_job(
        _wrap(app, "daily_rollup", _daily_rollup), "cron", hour=23, minute=55, id="rollup"
    )
    scheduler.add_job(
        _wrap(app, "monthly_sheets", _monthly_sheets), "cron", day=1, hour=0, minute=10, id="monthly"
    )
    scheduler.add_job(
        _wrap(app, "refresh_token", _refresh_token), "cron", hour=3, minute=0, id="token"
    )
    scheduler.add_job(
        _wrap(app, "reconcile", _reconcile), "cron", hour=2, minute=0, id="reconcile"
    )
    scheduler.start()
    app.extensions["scheduler"] = scheduler
    log.info("scheduler started: flush=%ss", app.config["WRITE_FLUSH_SECONDS"])
    return scheduler
