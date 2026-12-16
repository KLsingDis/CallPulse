from __future__ import annotations

import asyncio
import logging
import secrets
from contextlib import asynccontextmanager
from dataclasses import dataclass
from datetime import date
from typing import Any

from fastapi import Depends, FastAPI, Header, HTTPException, Query, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse

from .bot_events import (
    BotEventIgnored,
    BotEventInvalid,
    parse_bot_event,
    url_verification_challenge,
    verify_event_signature,
)
from .config import Settings, get_settings
from .db import Database
from .feishu import FeishuClient
from .models import RegisterDocIn, ReportIn, iso_now, mask_device, mask_person
from .resolver import DocResolver
from .security import (
    RateLimiter,
    RequestGuardMiddleware,
    SecurityMetrics,
)
from .sync import Alerter, FeishuSyncer

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)s %(name)s: %(message)s",
)
logger = logging.getLogger("callpulse")


@dataclass(frozen=True)
class ReportIdentity:
    """Identity derived from a server-issued token, never from the payload."""

    person: str | None
    label: str


def _build(
    settings: Settings,
) -> tuple[Database, FeishuClient, DocResolver, FeishuSyncer]:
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


def _validate_startup(settings: Settings) -> None:
    if not settings.write_auth_configured:
        raise RuntimeError(
            "未配置上报凭证：请设置 REPORT_TOKENS（推荐，按人/设备独立）或 REPORT_TOKEN"
        )
    if (
        settings.report_token
        and settings.report_token_bindings
        and not settings.allow_shared_report_token
    ):
        logger.warning(
            "已配置 REPORT_TOKENS，共享 REPORT_TOKEN 将被拒绝（除非 ALLOW_SHARED_REPORT_TOKEN=true）"
        )
    if settings.feishu_bot_ingest_enabled:
        if not settings.feishu_verification_token:
            raise RuntimeError("启用群机器人写入时必须配置 FEISHU_VERIFICATION_TOKEN")
        if not settings.feishu_bot_chat_id:
            raise RuntimeError("启用群机器人写入时必须配置 FEISHU_BOT_CHAT_ID")
    if not settings.admin_token:
        logger.warning("ADMIN_TOKEN 未配置：管理接口已关闭")
    if not settings.feishu_app_id or not settings.feishu_app_secret:
        logger.error("飞书应用凭证未配置，无法写入表格")


@asynccontextmanager
async def lifespan(app: FastAPI):
    settings = get_settings()
    _validate_startup(settings)
    db, client, resolver, syncer = _build(settings)
    app.state.settings = settings
    app.state.db = db
    app.state.client = client
    app.state.resolver = resolver
    app.state.syncer = syncer
    task = asyncio.create_task(_sync_loop(syncer, settings.sync_interval_seconds))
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


app = FastAPI(title="CallPulse Feishu Sync", version="1.1.0", lifespan=lifespan)

_initial_settings = get_settings()
_rate_limiter = RateLimiter(
    per_minute=_initial_settings.rate_limit_per_minute,
    burst=_initial_settings.rate_limit_burst,
)
_security_metrics = SecurityMetrics()
app.add_middleware(
    RequestGuardMiddleware,
    max_body_bytes=_initial_settings.max_body_bytes,
    limiter=_rate_limiter,
    metrics=_security_metrics,
)


def _client_ip(request: Request) -> str:
    forwarded = request.headers.get("x-forwarded-for", "").split(",")[0].strip()
    peer = request.client.host if request.client else ""
    if forwarded and (
        peer in {"127.0.0.1", "::1"}
        or peer.startswith("172.")
        or peer.startswith("10.")
        or peer.startswith("192.168.")
    ):
        return forwarded
    return peer or "unknown"


def _resolve_identity(
    authorization: str | None, x_report_token: str | None
) -> ReportIdentity:
    settings: Settings = get_settings()
    if not settings.write_auth_configured:
        raise HTTPException(
            status_code=503, detail="server report token is not configured"
        )
    supplied = x_report_token or ""
    if not supplied and authorization and authorization.lower().startswith("bearer "):
        supplied = authorization[7:].strip()
    if not supplied:
        raise HTTPException(status_code=401, detail="invalid report token")

    matched: ReportIdentity | None = None
    for token, person in settings.report_token_bindings.items():
        if secrets.compare_digest(supplied, token):
            matched = ReportIdentity(person=person, label="bound")
    allow_shared = bool(settings.report_token) and (
        not settings.report_token_bindings or settings.allow_shared_report_token
    )
    if (
        matched is None
        and allow_shared
        and secrets.compare_digest(supplied, settings.report_token)
    ):
        matched = ReportIdentity(person=None, label="shared")
    if matched is None:
        raise HTTPException(status_code=401, detail="invalid report token")
    return matched


def _guard_identity(
    request: Request,
    authorization: str | None,
    x_report_token: str | None,
) -> ReportIdentity:
    try:
        return _resolve_identity(authorization, x_report_token)
    except HTTPException as exc:
        kind = "auth_failed" if exc.status_code in {401, 503} else "authz_denied"
        _security_metrics.record(kind, _client_ip(request))
        raise


async def require_report_token(
    request: Request,
    authorization: str | None = Header(default=None),
    x_report_token: str | None = Header(default=None, alias="X-Report-Token"),
) -> None:
    _guard_identity(request, authorization, x_report_token)


async def require_report_identity(
    request: Request,
    authorization: str | None = Header(default=None),
    x_report_token: str | None = Header(default=None, alias="X-Report-Token"),
) -> ReportIdentity:
    return _guard_identity(request, authorization, x_report_token)


async def require_admin(
    request: Request,
    x_admin_token: str | None = Header(default=None, alias="X-Admin-Token"),
) -> None:
    settings: Settings = get_settings()
    if not settings.admin_token:
        raise HTTPException(status_code=404, detail="admin endpoints are disabled")
    allowlist = settings.admin_ip_allowlist_entries
    if allowlist and _client_ip(request) not in allowlist:
        raise HTTPException(status_code=403, detail="admin access denied")
    if not x_admin_token or not secrets.compare_digest(
        x_admin_token, settings.admin_token
    ):
        raise HTTPException(status_code=401, detail="invalid admin token")


@app.get("/healthz")
async def healthz() -> dict[str, Any]:
    return {"ok": True}


@app.get("/api/v1/ping", dependencies=[Depends(require_report_token)])
async def ping() -> dict[str, Any]:
    return {"ok": True, "time": iso_now()}


@app.post("/api/v1/feishu/events")
async def feishu_events(request: Request) -> dict[str, Any]:
    """Receive Feishu bot events (im.message.receive_v1).

    Disabled by default. Group-bot messages cannot prove the sender's identity,
    so production data must come from the authenticated report API.
    """
    settings: Settings = get_settings()
    if not settings.feishu_bot_ingest_enabled:
        _security_metrics.record("bot_rejected", _client_ip(request))
        raise HTTPException(status_code=403, detail="bot ingest is disabled")
    raw_body = await request.body()
    try:
        verify_event_signature(dict(request.headers), raw_body, settings)
    except BotEventInvalid as exc:
        _security_metrics.record("bot_rejected", _client_ip(request))
        raise HTTPException(status_code=403, detail=str(exc)) from exc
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
    if not db.mark_message_processed(parsed.message_id):
        logger.info("飞书消息 %s 已处理过，跳过重复写入", parsed.message_id or "-")
        return {"code": 0, "duplicate": True}

    updated = db.upsert_report(parsed.report)
    db.record_audit(
        actor="feishu-bot",
        action="report.bot",
        detail=(
            f"{mask_person(parsed.report.person)} {parsed.report.date.isoformat()} "
            f"out={parsed.report.outgoing} in={parsed.report.incoming} "
            f"msg={parsed.message_id or '-'}"
        ),
    )
    if not updated:
        logger.info("忽略过期飞书上报消息=%s", parsed.message_id or "-")
        return {"code": 0, "stale": True}

    logger.info(
        "飞书机器人收到上报 %s %s 外呼=%s 消息=%s",
        parsed.report.date.isoformat(),
        mask_person(parsed.report.person),
        parsed.report.outgoing,
        parsed.message_id or "-",
    )
    # 事件先返回 200，写入在后台进行；失败由同步循环重试。
    asyncio.create_task(app.state.syncer.sync_date(parsed.report.date))
    return {"code": 0}


@app.post("/api/v1/reports")
async def submit_report(
    report: ReportIn,
    request: Request,
    identity: ReportIdentity = Depends(require_report_identity),
) -> dict[str, Any]:
    if identity.person is not None and report.person != identity.person:
        raise HTTPException(
            status_code=403, detail="token is not authorized for this person"
        )
    db: Database = app.state.db
    updated = db.upsert_report(report)
    db.record_audit(
        actor=identity.person or identity.label,
        action="report.api",
        detail=(
            f"{mask_person(report.person)} {report.date.isoformat()} "
            f"out={report.outgoing} in={report.incoming} slot={report.slot or '-'} "
            f"ip={_client_ip(request)} updated={updated}"
        ),
    )
    if not updated:
        _security_metrics.record("stale_report", _client_ip(request))
        logger.info(
            "忽略过期上报 %s %s",
            report.date.isoformat(),
            mask_person(report.person),
        )
        return {
            "ok": True,
            "queued": False,
            "stale": True,
            "person": report.person,
            "date": report.date.isoformat(),
            "outgoing": report.outgoing,
        }
    logger.info(
        "收到上报 %s %s 外呼=%s 来电=%s 设备=%s",
        report.date.isoformat(),
        mask_person(report.person),
        report.outgoing,
        report.incoming,
        mask_device(report.device_id),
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
        app.state.db.record_audit("admin", "sync.day", day.isoformat())
        outcome = await syncer.sync_date(day)
        return {"ok": True, "outcome": outcome.as_dict()}
    app.state.db.record_audit("admin", "sync.pending", "")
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
        logger.exception("查询文档失败")
        raise HTTPException(status_code=502, detail="document lookup failed") from exc


@app.post("/api/v1/admin/register-doc", dependencies=[Depends(require_admin)])
async def admin_register_doc(payload: RegisterDocIn) -> dict[str, Any]:
    db: Database = app.state.db
    db.register_doc(
        payload.month,
        payload.spreadsheet_token,
        payload.sheet_id,
        payload.title,
    )
    app.state.db.record_audit("admin", "register_doc", payload.month)
    app.state.resolver._cache.pop(payload.month, None)  # noqa: SLF001
    return {"ok": True, "month": payload.month}


@app.get("/api/v1/admin/audit", dependencies=[Depends(require_admin)])
async def admin_audit(limit: int = Query(default=100, ge=1, le=500)) -> dict[str, Any]:
    db: Database = app.state.db
    return {"ok": True, "items": db.recent_audit(limit)}


@app.get("/api/v1/admin/security", dependencies=[Depends(require_admin)])
async def admin_security() -> dict[str, Any]:
    """Protected security event counters since process start (no personal data)."""
    return {
        "ok": True,
        "since": "process_start",
        "counts": _security_metrics.snapshot(),
    }


@app.exception_handler(RequestValidationError)
async def validation_error_handler(
    request, exc: RequestValidationError
) -> JSONResponse:
    logger.info("请求校验失败：%s %s", request.method, request.url.path)
    return JSONResponse(
        status_code=422,
        content={"ok": False, "error": "invalid request"},
    )


@app.exception_handler(Exception)
async def unhandled_exception_handler(request, exc: Exception) -> JSONResponse:
    logger.exception("未处理异常：%s %s", request.method, request.url.path)
    return JSONResponse(
        status_code=500,
        content={"ok": False, "error": "internal server error"},
    )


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
