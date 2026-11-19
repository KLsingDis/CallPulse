"""Parse a Feishu sheet grid and locate the cell for a person and a date.

The monthly sheet can be laid out in one of three common ways:

matrix (people as rows, dates as columns):
    姓名      11-01  11-02  11-03
    张三      12     18     21

long (one row per person and date):
    日期         姓名    外呼量
    2026-11-03   张三    21

transposed (dates as rows, people as columns):
    姓名      张三    李四
    11-01     12      7
    11-02     18      9

`locate_cell` detects the layout and returns a zero-based (row, column) pair.
"""

from __future__ import annotations

import re
from dataclasses import dataclass
from datetime import date, datetime, timedelta
from typing import Any, Iterable, Sequence


class LayoutError(Exception):
    """Base error for layout detection."""


class PersonNotFound(LayoutError):
    """The person is not present in the sheet."""


class DateNotFound(LayoutError):
    """The date column/row is not present in the sheet."""


class EmptyGrid(LayoutError):
    """The sheet returned no values."""


@dataclass(frozen=True)
class CellPosition:
    row: int
    column: int
    layout: str

    def a1(self) -> str:
        return f"{column_letter(self.column)}{self.row + 1}"


@dataclass
class Grid:
    values: list[list[Any]]

    @property
    def rows(self) -> int:
        return len(self.values)

    @property
    def columns(self) -> int:
        return max((len(row) for row in self.values), default=0)

    def cell(self, row: int, column: int) -> Any:
        if row < 0 or row >= len(self.values):
            return None
        current = self.values[row]
        if column < 0 or column >= len(current):
            return None
        return current[column]

    def row(self, index: int) -> list[Any]:
        if index < 0 or index >= len(self.values):
            return []
        return self.values[index]


_NAME_HEADERS = {
    "姓名",
    "名字",
    "人员",
    "员工",
    "坐席",
    "销售",
    "业务员",
    "负责人",
    "name",
    "person",
    "agent",
    "sales",
}

_DATE_HEADERS = {
    "日期",
    "时间",
    "统计日期",
    "date",
    "day",
}

_METRIC_HEADERS = {
    "外呼量",
    "外呼",
    "外呼数",
    "电话量",
    "电话数",
    "去电",
    "去电数",
    "呼出",
    "呼出量",
    "拨打",
    "拨打数",
    "通话数",
    "outgoing",
    "calls",
    "call count",
}

_FULL_DATE_RE = re.compile(
    r"(?<!\d)(\d{4})\s*[-/.年]\s*(\d{1,2})\s*[-/.月]\s*(\d{1,2})\s*[日号]?"
)
_MONTH_DAY_RE = re.compile(
    r"(?<!\d)(\d{1,2})\s*[-/.月]\s*(\d{1,2})\s*[日号]?(?!\d)"
)
_DAY_ONLY_RE = re.compile(r"^\s*(\d{1,2})\s*[日号]?\s*$")
_MONTH_ONLY_RE = re.compile(r"^\s*\d{1,2}\s*月\s*$")
_WEEKDAY_SUFFIX_RE = re.compile(
    r"(星期|周|礼拜)[一二三四五六日天]", re.IGNORECASE
)


def cell_text(value: Any) -> str:
    if value is None:
        return ""
    if isinstance(value, bool):
        return "TRUE" if value else "FALSE"
    if isinstance(value, float) and value.is_integer():
        return str(int(value))
    if isinstance(value, datetime):
        return value.strftime("%Y-%m-%d")
    if isinstance(value, date):
        return value.strftime("%Y-%m-%d")
    return str(value).strip()


def normalize_text(value: Any) -> str:
    text = cell_text(value).replace("\u3000", " ")
    text = re.sub(r"\s+", "", text)
    return text.casefold()


def normalize_person(value: Any) -> str:
    return normalize_text(value)


def column_letter(index: int) -> str:
    if index < 0:
        raise ValueError("column index must be non-negative")
    result = ""
    current = index + 1
    while current:
        current, remainder = divmod(current - 1, 26)
        result = chr(ord("A") + remainder) + result
    return result


def _serial_to_date(serial: float) -> date:
    # Excel/Lark serial date, 1 = 1900-01-01, with the 1900 leap-year quirk.
    return date(1899, 12, 30) + timedelta(days=int(serial))


def parse_day(value: Any, year: int, month: int) -> int | None:
    """Return the day-of-month for a date cell, or None if it is not one."""
    if value is None or isinstance(value, bool):
        return None

    if isinstance(value, (date, datetime)):
        if value.year == year and value.month == month:
            return value.day
        return None

    if isinstance(value, (int, float)):
        if 1 <= value <= 31 and float(value).is_integer():
            return int(value)
        if 20000 <= value <= 80000:
            parsed = _serial_to_date(float(value))
            if parsed.year == year and parsed.month == month:
                return parsed.day
        return None

    text = cell_text(value)
    if not text:
        return None

    # Numeric strings: "3", "46327", "20261103"
    if text.isdigit():
        number = int(text)
        if 1 <= number <= 31:
            return number
        if 20000 <= number <= 80000:
            parsed = _serial_to_date(number)
            if parsed.year == year and parsed.month == month:
                return parsed.day
            return None
        if len(text) == 8:
            found_year, found_month, found_day = int(text[:4]), int(text[4:6]), int(text[6:])
            if found_year == year and found_month == month and 1 <= found_day <= 31:
                return found_day
            return None

    # "2026-11-03", "2026/11/3", "2026年11月3日"
    match = _FULL_DATE_RE.search(text)
    if match:
        found_year, found_month, found_day = (int(part) for part in match.groups())
        if found_year == year and found_month == month and 1 <= found_day <= 31:
            return found_day
        return None

    # "11-03", "11/3", "11月3日"
    match = _MONTH_DAY_RE.search(text)
    if match:
        found_month, found_day = (int(part) for part in match.groups())
        if found_month == month and 1 <= found_day <= 31:
            return found_day
        return None

    # "3日", "3号"
    match = _DAY_ONLY_RE.match(text)
    if match:
        found_day = int(match.group(1))
        if 1 <= found_day <= 31:
            return found_day
        return None

    return None


def _looks_like_date(value: Any, year: int, month: int) -> bool:
    return parse_day(value, year, month) is not None


def _find_header_row(grid: Grid, year: int, month: int) -> int | None:
    """Find the row that contains the most date cells."""
    best_row = None
    best_score = 0
    for row_index in range(min(grid.rows, 20)):
        row = grid.row(row_index)
        score = sum(1 for value in row if _looks_like_date(value, year, month))
        if score > best_score:
            best_score = score
            best_row = row_index
    if best_score >= 2:
        return best_row
    if best_score == 1 and best_row is not None:
        row = grid.row(best_row)
        if any(
            normalize_text(value) in _NAME_HEADERS
            or normalize_text(value) in _DATE_HEADERS
            for value in row
        ):
            return best_row
    return None


def _row_contains_person(grid: Grid, row: int, person: str, limit: int) -> int | None:
    target = normalize_person(person)
    for column in range(min(limit, grid.columns)):
        if normalize_person(grid.cell(row, column)) == target:
            return column
    return None


def _find_long_layout(
    grid: Grid, day: date, person: str, metric_headers: set[str] | None = None
) -> CellPosition | None:
    target = normalize_person(person)
    metrics = _METRIC_HEADERS | {
        normalize_text(value) for value in (metric_headers or set())
    }
    for row_index in range(min(grid.rows, 20)):
        row = [normalize_text(value) for value in grid.row(row_index)]
        name_columns = [
            index for index, value in enumerate(row) if value in _NAME_HEADERS
        ]
        date_columns = [
            index for index, value in enumerate(row) if value in _DATE_HEADERS
        ]
        if not name_columns or not date_columns:
            continue

        metric_columns = [
            index for index, value in enumerate(row) if value in metrics
        ]
        if not metric_columns:
            continue

        name_column = name_columns[0]
        date_column = date_columns[0]
        metric_column = metric_columns[0]

        for candidate_row in range(row_index + 1, grid.rows):
            if normalize_person(grid.cell(candidate_row, name_column)) != target:
                continue
            parsed_day = parse_day(grid.cell(candidate_row, date_column), day.year, day.month)
            if parsed_day == day.day:
                return CellPosition(candidate_row, metric_column, "long")

        if any(
            normalize_person(grid.cell(candidate_row, name_column)) == target
            for candidate_row in range(row_index + 1, grid.rows)
        ):
            raise DateNotFound(
                f"找到人员 {person}，但没有找到日期 {day.isoformat()} 对应的行"
            )
        raise PersonNotFound(f"表格中没有找到人员 {person}")
    return None


def _find_transposed_layout(
    grid: Grid, day: date, person: str
) -> CellPosition | None:
    """Dates down rows, people across one header row."""
    best_date_column = None
    best_count = 0
    for column in range(grid.columns):
        count = sum(
            1
            for row in range(min(grid.rows, 120))
            if _looks_like_date(grid.cell(row, column), day.year, day.month)
        )
        if count > best_count:
            best_count = count
            best_date_column = column

    if best_date_column is None or best_count < 5:
        return None

    target = normalize_person(person)
    for row_index in range(min(grid.rows, 20)):
        person_column = _row_contains_person(grid, row_index, person, grid.columns)
        if person_column is None:
            continue
        # The person row must be a header row. In a normal "people as rows"
        # sheet, the row that contains the person also contains that day's
        # date in the date column, so it cannot be a transposed header.
        if parse_day(
            grid.cell(row_index, best_date_column), day.year, day.month
        ) is not None:
            continue
        for candidate_row in range(row_index + 1, grid.rows):
            if parse_day(
                grid.cell(candidate_row, best_date_column), day.year, day.month
            ) == day.day:
                return CellPosition(candidate_row, person_column, "transposed")
        raise DateNotFound(
            f"找到人员 {person}，但没有找到日期 {day.isoformat()} 对应的行"
        )
    return None


def _find_matrix_layout(
    grid: Grid,
    day: date,
    person: str,
    header_row: int | None,
    name_column: int | None,
) -> CellPosition:
    if header_row is None:
        header_row = _find_header_row(grid, day.year, day.month)
    if header_row is None:
        raise DateNotFound(
            f"没有找到日期表头（月份 {day.year}-{day.month:02d}），请用 inspect 检查表格结构"
        )

    day_columns: dict[int, int] = {}
    for column in range(grid.columns):
        parsed_day = parse_day(grid.cell(header_row, column), day.year, day.month)
        if parsed_day is not None and parsed_day not in day_columns:
            day_columns[parsed_day] = column

    if day.day not in day_columns:
        raise DateNotFound(
            f"表头中没有找到 {day.month} 月 {day.day} 日对应的列"
        )
    date_column = day_columns[day.day]

    target = normalize_person(person)
    person_row = None
    person_column = None

    candidate_columns: Iterable[int]
    if name_column is not None:
        candidate_columns = [name_column]
    else:
        candidate_columns = range(min(grid.columns, 8))

    for column in candidate_columns:
        for row_index in range(header_row + 1, grid.rows):
            if normalize_person(grid.cell(row_index, column)) == target:
                person_row = row_index
                person_column = column
                break
        if person_row is not None:
            break

    if person_row is None:
        # Fall back to the most name-like column, so the error is useful.
        person_column = name_column
        if person_column is None:
            person_column = _guess_name_column(grid, header_row, date_column)
        candidates = [
            normalize_person(grid.cell(row_index, person_column))
            for row_index in range(header_row + 1, grid.rows)
            if normalize_person(grid.cell(row_index, person_column))
        ]
        preview = "、".join(candidates[:8])
        raise PersonNotFound(
            f"表格中没有找到人员 {person}（姓名列预览：{preview or '空'}）"
        )

    return CellPosition(person_row, date_column, "matrix")


def _guess_name_column(grid: Grid, header_row: int, date_column: int) -> int:
    best_column = 0
    best_score = -1
    for column in range(min(grid.columns, 6)):
        if column == date_column:
            continue
        values = [
            normalize_text(grid.cell(row, column))
            for row in range(header_row + 1, grid.rows)
        ]
        names = [
            value
            for value in values
            if value
            and not value.replace(".", "").replace("-", "").isdigit()
            and len(value) <= 20
        ]
        score = len(set(names))
        if score > best_score:
            best_score = score
            best_column = column
    return best_column


def locate_cell(
    grid: Grid,
    day: date,
    person: str,
    *,
    header_row: int | None = None,
    name_column: int | None = None,
    layout: str = "auto",
    metric_headers: set[str] | None = None,
) -> CellPosition:
    if not grid.values or grid.columns == 0:
        raise EmptyGrid("表格没有返回任何数据")
    if not person.strip():
        raise PersonNotFound("人员姓名为空")

    layout = (layout or "auto").strip().lower()
    if layout not in {"auto", "matrix", "long", "transposed"}:
        raise LayoutError(f"未知的表格布局：{layout}")

    if layout in {"auto", "long"}:
        result = _find_long_layout(grid, day, person, metric_headers)
        if result is not None:
            return result
        if layout == "long":
            raise LayoutError("没有识别到长表布局（需要同时包含日期、姓名、外呼量表头）")

    if layout in {"auto", "transposed"}:
        result = _find_transposed_layout(grid, day, person)
        if result is not None:
            return result
        if layout == "transposed":
            raise PersonNotFound(f"转置表格中没有找到人员 {person}")

    return _find_matrix_layout(grid, day, person, header_row, name_column)
