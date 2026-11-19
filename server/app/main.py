from __future__ import annotations

import asyncio
import logging
import secrets
from contextlib import asynccontextmanager
from datetime import date
from typing import Any

from fastapi import Depends, FastAPI, Header, HTTPException, Query, Request
from fastapi.responses import JSONResponse

from .bot_events import (
    BotEventIgnored,
    BotEventInvalid,
    parse_bot_event,
    url_verification_challenge,
)
from .config import Settings, get_settings
from .db import Database
from .feishu import FeishuClient
from .models import RegisterDocIn, ReportIn, iso_now
from .resolver import DocResolver
from .sync import Alerter, FeishuSyncer

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)s %(name)s: %(message)s",
)
logger = logging.getLogger("callpulse")


def _build(settings: Settings) -> tuple[Database, FeishuClient, DocResolver, FeishuSyncer]:
    db = Database(settings.database_path)
    db.init()
    client = FeishuClient(settings)
    resolver = DocResolver(settings, client, db)
    alerter = Alerter(client, settings)
    syncer = FeishuSyncer(settings, db, client, resolver, alerter)
    return db, client, resolver, syncer


async def _sync_loop(syncer: FeishuSyncer, interval: int) -> None:
    while True:
        try:
            await syncer.reconcile_if_needed()
        except asyncio.CancelledError:
            raise
        except Exception:  # noqa: BLE001
            logger.exception("每日复核异常，稍后重试")
        try:
            await syncer.sync_pending()
        except asyncio.CancelledError:
            raise
        except Exception:  # noqa: BLE001
            logger.exception("同步循环异常，稍后重试")
        await asyncio.sleep(max(10, interval))


@asynccontextmanager
async def lifespan(app: FastAPI):
    settings = get_settings()
    if not settings.report_token:
        logger.warning("REPORT_TOKEN 未配置：仅影响服务器 API 模式，群机器人模式不受影响")
    if not settings.feishu_app_id or not settings.feishu_app_secret:
        logger.error("飞书应用凭证未配置，无法写入表格")
    db, client, resolver, syncer = _build(settings)
    app.state.settings = settings
    app.state.db = db
    app.state.client = client
    app.state.resolver = resolver
    app.state.syncer = syncer
    task = asyncio.create_task(
        _sync_loop(syncer, settings.sync_interval_seconds)
    )
    logger.info("CallPulse 同步服务已启动")
    try:
        yield
    finally:
        task.cancel()
        try:
            await task
        except asyncio.CancelledError:
            pass
        await client.close()


app = FastAPI(title="CallPulse Feishu Sync", version="1.0.0", lifespan=lifespan)


async def require_report_token(
    authorization: str | None = Header(default=None),
    x_report_token: str | None = Header(default=None, alias="X-Report-Token"),
) -> None:
    settings: Settings = get_settings()
    if not settings.report_token:
        raise HTTPException(status_code=503, detail="server report token is not configured")
    supplied = x_report_token or ""
    if not supplied and authorization and authorization.lower().startswith("bearer "):
        supplied = authorization[7:].strip()
    if not supplied or not secrets.compare_digest(supplied, settings.report_token):
        raise HTTPException(status_code=401, detail="invalid report token")


async def require_admin(
    x_admin_token: str | None = Header(default=None, alias="X-Admin-Token"),
) -> None:
    settings: Settings = get_settings()
    if not settings.admin_token:
        raise HTTPException(status_code=404, detail="admin endpoints are disabled")
    if not x_admin_token or not secrets.compare_digest(
        x_admin_token, settings.admin_token
    ):
        raise HTTPException(status_code=401, detail="invalid admin token")


@app.get("/healthz")
async def healthz() -> dict[str, Any]:
    return {"ok": True, "time": iso_now()}


@app.get("/api/v1/ping", dependencies=[Depends(require_report_token)])
async def ping() -> dict[str, Any]:
    return {"ok": True, "time": iso_now()}


@app.post("/api/v1/feishu/events")
async def feishu_events(request: Request) -> dict[str, Any]:
    """Receive Feishu bot events (im.message.receive_v1).

    The app posts a text message to a custom group-bot webhook. The self-built
    bot in the same group receives that message through event subscription and
    forwards it here. The custom bot's message is a bot message, so the app
    needs the "receive messages from other bots" scope.
    """
    settings: Settings = get_settings()
    try:
        body = await request.json()
    except Exception as exc:  # noqa: BLE001
        raise HTTPException(status_code=400, detail="invalid JSON") from exc
    if not isinstance(body, dict):
        raise HTTPException(status_code=400, detail="event body must be an object")

    try:
        challenge = url_verification_challenge(body, settings)
    except BotEventInvalid as exc:
        raise HTTPException(status_code=403, detail=str(exc)) from exc
    if challenge is not None:
        return {"challenge": challenge}

    try:
        parsed = parse_bot_event(body, settings)
    except BotEventIgnored as exc:
        logger.info("忽略飞书事件：%s", exc)
        return {"code": 0}
    except BotEventInvalid as exc:
        logger.warning("飞书事件无效：%s", exc)
        raise HTTPException(status_code=400, detail=str(exc)) from exc

    db: Database = app.state.db
    db.upsert_report(parsed.report)
    if not db.mark_message_processed(parsed.message_id):
        logger.info("飞书消息 %s 已处理过，跳过重复写入", parsed.message_id)
        return {"code": 0, "duplicate": True}

    logger.info(
        "飞书机器人收到上报 %s %s 外呼=%s 消息=%s",
        parsed.report.date.isoformat(),
        parsed.report.person,
        parsed.report.outgoing,
        parsed.message_id or "-",
    )
    # 事件先返回 200，写入在后台进行；失败由同步循环重试。
    asyncio.create_task(app.state.syncer.sync_date(parsed.report.date))
    return {"code": 0}


@app.post(
    "/api/v1/reports",
    dependencies=[Depends(require_report_token)],
)
async def submit_report(report: ReportIn) -> dict[str, Any]:
    db: Database = app.state.db
    db.upsert_report(report)
    logger.info(
        "收到上报 %s %s 外呼=%s 来电=%s 设备=%s",
        report.date.isoformat(),
        report.person,
        report.outgoing,
        report.incoming,
        report.device_id or "-",
    )
    return {
        "ok": True,
        "queued": True,
        "person": report.person,
        "date": report.date.isoformat(),
        "outgoing": report.outgoing,
    }


@app.get("/api/v1/admin/status", dependencies=[Depends(require_admin)])
async def admin_status(
    day: date | None = Query(alias="date", default=None),
) -> dict[str, Any]:
    day = day or date.today()
    db: Database = app.state.db
    reports = db.reports_for_date(day)
    return {
        "date": day.isoformat(),
        "reports": reports,
        "pending": sum(1 for item in reports if not item.get("synced_at")),
    }


@app.post("/api/v1/admin/sync", dependencies=[Depends(require_admin)])
async def admin_sync(
    day: date | None = Query(alias="date", default=None),
) -> dict[str, Any]:
    syncer: FeishuSyncer = app.state.syncer
    if day:
        app.state.db.reset_synced(day)
        outcome = await syncer.sync_date(day)
        return {"ok": True, "outcome": outcome.as_dict()}
    outcomes = await syncer.sync_pending()
    return {"ok": True, "outcomes": [outcome.as_dict() for outcome in outcomes]}


@app.get("/api/v1/admin/doc", dependencies=[Depends(require_admin)])
async def admin_doc(
    day: date | None = Query(alias="date", default=None),
) -> dict[str, Any]:
    day = day or date.today()
    resolver: DocResolver = app.state.resolver
    try:
        return {"ok": True, **(await resolver.describe(day))}
    except Exception as exc:  # noqa: BLE001
        raise HTTPException(status_code=502, detail=str(exc)) from exc


@app.post("/api/v1/admin/register-doc", dependencies=[Depends(require_admin)])
async def admin_register_doc(payload: RegisterDocIn) -> dict[str, Any]:
    db: Database = app.state.db
    db.register_doc(
        payload.month,
        payload.spreadsheet_token,
        payload.sheet_id,
        payload.title,
    )
    app.state.resolver._cache.pop(payload.month, None)  # noqa: SLF001
    return {"ok": True, "month": payload.month}


@app.exception_handler(Exception)
async def unhandled_exception_handler(request, exc: Exception) -> JSONResponse:
    logger.exception("未处理异常：%s %s", request.method, request.url.path)
    return JSONResponse(status_code=500, content={"ok": False, "error": str(exc)})


def main() -> None:
    import uvicorn

    uvicorn.run(
        "app.main:app",
        host="0.0.0.0",
        port=8000,
        reload=False,
        log_level="info",
    )


if __name__ == "__main__":
    main()
