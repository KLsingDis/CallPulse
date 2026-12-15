"""Sheet headers and typed-cell builders.

腾讯文档在线表格的 CellValue 只支持 text / number / link / time / location / select，
没有公式类型 —— 公式只在模板里人工维护，服务端只写数据。
"""

from __future__ import annotations

from datetime import datetime
from typing import Any

DETAIL_HEADERS = [
    "日期", "公司", "姓名", "工号", "时段",
    "呼出次数", "呼入次数", "通话总时长(秒)", "有效接通数",
    "采集时间", "上传时间", "设备标识",
    "去重窗口(分)", "过滤短号", "记录ID",
]

DAILY_HEADERS = [
    "日期", "公司", "姓名", "工号",
    "呼出", "呼入", "通话时长(秒)", "有效接通",
    "最后采集时间", "上报次数", "目标", "异常标记",
]

# 1 = number, 0 = text
DETAIL_TYPES = [0, 0, 0, 0, 0, 1, 1, 1, 1, 0, 0, 0, 1, 0, 0]
DAILY_TYPES = [0, 0, 0, 0, 1, 1, 1, 1, 0, 1, 1, 0]


def cell(value: Any, is_number: bool) -> dict:
    if is_number:
        return {"type": "number", "value": int(value or 0)}
    return {"type": "text", "value": "" if value is None else str(value)}


def pack_row(values: list[Any], types: list[int]) -> list[dict]:
    return [cell(v, bool(t)) for v, t in zip(values, types, strict=False)]


def unpack_row(cells: list[dict]) -> list[Any]:
    return [c.get("value") for c in cells]


def fmt_time(iso_value: str) -> str:
    """'2026-11-18T12:00:03+08:00' -> '2026-11-18 12:00:03'."""
    try:
        dt = datetime.fromisoformat(iso_value.replace("Z", "+00:00"))
        return dt.strftime("%Y-%m-%d %H:%M:%S")
    except (ValueError, AttributeError):
        return str(iso_value or "")


def detail_row(upload: dict, employee: dict, company: dict) -> list[dict]:
    values = [
        upload["date"],
        company["name"],
        employee["name"],
        employee.get("employee_no") or "",
        upload["slot"],
        upload["outgoing"],
        upload["incoming"],
        upload["duration_sec"],
        upload["connected"],
        fmt_time(upload["captured_at"]),
        fmt_time(upload.get("created_at") or upload["captured_at"]),
        str(employee["device_id"])[-8:],
        upload["dedup_minutes"],
        "是" if upload["filter_short"] else "否",
        upload["client_id"],
    ]
    return pack_row(values, DETAIL_TYPES)


def daily_row(summary: dict, employee: dict, company: dict) -> list[dict]:
    values = [
        summary["date"],
        company["name"],
        employee["name"],
        employee.get("employee_no") or "",
        summary["outgoing"],
        summary["incoming"],
        summary["duration_sec"],
        summary["connected"],
        fmt_time(summary["last_captured_at"]),
        summary["upload_count"],
        employee.get("target") or 0,
        summary.get("abnormal") or "",
    ]
    return pack_row(values, DAILY_TYPES)


def headers_row(kind: str) -> list[dict]:
    if kind == "detail":
        return [cell(h, False) for h in DETAIL_HEADERS]
    return [cell(h, False) for h in DAILY_HEADERS]
