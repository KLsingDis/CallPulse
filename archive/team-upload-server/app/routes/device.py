"""Device registration and identity binding."""

from __future__ import annotations

import re
import sqlite3

from flask import Blueprint, current_app, g, request

from ..auth import issue_token, require_auth
from ..db import execute, query_one
from ..errors import ApiError
from ..utils import new_id, now_iso, ok

bp = Blueprint("device", __name__)

_NAME_RE = re.compile(r"^[\w\u4e00-\u9fff·.\- ]{2,20}$", re.UNICODE)


def _slots(company: dict) -> list[str]:
    return [s.strip() for s in (company["configured_slots"] or "").split(",") if s.strip()]


@bp.post("/device/register")
def register():
    body = request.get_json(silent=True) or {}
    company_code = str(body.get("companyCode") or "").strip().upper()
    name = str(body.get("name") or "").strip()
    employee_no = str(body.get("employeeNo") or "").strip() or None
    device_id = str(body.get("deviceId") or "").strip()
    invite_code = str(body.get("inviteCode") or "").strip()

    if not company_code:
        raise ApiError("COMPANY_REQUIRED", "请填写公司编码", 400)
    if not _NAME_RE.match(name):
        raise ApiError("NAME_INVALID", "姓名需为 2–20 个字符，不能包含特殊符号", 400)
    if employee_no and len(employee_no) > 32:
        raise ApiError("EMPLOYEE_NO_INVALID", "工号过长", 400)
    if not (8 <= len(device_id) <= 64):
        raise ApiError("DEVICE_ID_INVALID", "设备标识无效", 400)

    company = query_one(
        "SELECT * FROM companies WHERE id = ? AND enabled = 1", (company_code,)
    )
    if not company:
        raise ApiError("COMPANY_NOT_FOUND", "公司编码不存在或已停用", 404)
    if company.get("invite_code") and invite_code != company["invite_code"]:
        raise ApiError("INVITE_INVALID", "邀请码错误，请向管理员确认", 403)

    employee = query_one("SELECT * FROM employees WHERE device_id = ?", (device_id,))
    if employee:
        if employee["company_id"] != company["id"]:
            raise ApiError(
                "DEVICE_BOUND_OTHER_COMPANY",
                "该设备已绑定其他公司，请联系管理员解绑",
                409,
            )
        if employee["status"] != "active":
            raise ApiError("EMPLOYEE_DISABLED", "账号已停用，请联系管理员", 403)
        try:
            execute(
                "UPDATE employees SET name = ?, employee_no = ? WHERE id = ?",
                (name, employee_no, employee["id"]),
            )
        except sqlite3.IntegrityError as exc:
            raise ApiError("NAME_TAKEN", "已存在同名员工，请填写工号后重试", 409) from exc
        employee = query_one("SELECT * FROM employees WHERE id = ?", (employee["id"],))
    else:
        # 换机：同一公司下 姓名 + 工号 已存在，则把设备绑定到该员工
        employee = query_one(
            """
            SELECT * FROM employees
            WHERE company_id = ? AND name = ? AND COALESCE(employee_no, '') = ?
            """,
            (company["id"], name, employee_no or ""),
        )
        if employee:
            if employee["status"] != "active":
                raise ApiError("EMPLOYEE_DISABLED", "账号已停用，请联系管理员", 403)
            execute(
                "UPDATE employees SET device_id = ? WHERE id = ?",
                (device_id, employee["id"]),
            )
        else:
            employee_id = new_id("emp")
            try:
                execute(
                    """
                    INSERT INTO employees(
                        id, company_id, name, employee_no, device_id,
                        status, target, created_at
                    ) VALUES (?, ?, ?, ?, ?, 'active', 50, ?)
                    """,
                    (
                        employee_id,
                        company["id"],
                        name,
                        employee_no,
                        device_id,
                        now_iso(current_app.config["TZ"]),
                    ),
                )
            except sqlite3.IntegrityError as exc:
                raise ApiError(
                    "NAME_TAKEN", "已存在同名员工，请填写工号后重试", 409
                ) from exc
            employee = query_one("SELECT * FROM employees WHERE id = ?", (employee_id,))

    execute(
        "INSERT INTO audit_log(actor, action, detail, created_at) VALUES (?, ?, ?, ?)",
        (employee["id"], "device.register", f"{company['id']}/{name}", now_iso(current_app.config["TZ"])),
    )

    return ok(
        {
            "employeeId": employee["id"],
            "token": issue_token(employee["id"], employee["device_id"]),
            "company": {"id": company["id"], "name": company["name"]},
            "employee": {
                "name": employee["name"],
                "employeeNo": employee["employee_no"],
                "target": employee["target"],
            },
            "slots": _slots(company),
            "docUrl": company["doc_url"],
        }
    )


@bp.get("/config")
@require_auth
def get_config():
    employee = g.employee
    company = g.company
    return ok(
        {
            "company": {"id": company["id"], "name": company["name"]},
            "employee": {
                "id": employee["id"],
                "name": employee["name"],
                "employeeNo": employee["employee_no"],
                "target": employee["target"],
            },
            "slots": _slots(company),
            "dedupMinutes": current_app.config["DEFAULT_DEDUP_MINUTES"],
            "filterShortNumber": current_app.config["DEFAULT_FILTER_SHORT"],
            "docUrl": company["doc_url"],
            "serverTime": now_iso(current_app.config["TZ"]),
        }
    )
