from __future__ import annotations

import unittest
from datetime import date

from app.layout import (
    CellPosition,
    DateNotFound,
    EmptyGrid,
    Grid,
    PersonNotFound,
    locate_cell,
    parse_day,
)


class ParseDayTests(unittest.TestCase):
    def test_full_dates(self):
        self.assertEqual(parse_day("2026-11-03", 2026, 11), 3)
        self.assertEqual(parse_day("2026/11/3", 2026, 11), 3)
        self.assertEqual(parse_day("2026年11月3日", 2026, 11), 3)
        self.assertEqual(parse_day("2026-11-03 18:30:00", 2026, 11), 3)

    def test_short_dates(self):
        self.assertEqual(parse_day("11-03", 2026, 11), 3)
        self.assertEqual(parse_day("11/3", 2026, 11), 3)
        self.assertEqual(parse_day("11月3日", 2026, 11), 3)
        self.assertEqual(parse_day("3日", 2026, 11), 3)
        self.assertEqual(parse_day("3", 2026, 11), 3)

    def test_serial_dates(self):
        self.assertEqual(parse_day(46327, 2026, 11), 1)
        self.assertEqual(parse_day("46327", 2026, 11), 1)
        self.assertEqual(parse_day(46356, 2026, 11), 30)

    def test_wrong_month_or_header(self):
        self.assertIsNone(parse_day("2026-12-03", 2026, 11))
        self.assertIsNone(parse_day("12-03", 2026, 11))
        self.assertIsNone(parse_day("2026-11", 2026, 11))
        self.assertIsNone(parse_day("2026年11月", 2026, 11))
        self.assertIsNone(parse_day("姓名", 2026, 11))
        self.assertIsNone(parse_day(None, 2026, 11))


class MatrixLayoutTests(unittest.TestCase):
    def test_people_rows_dates_columns(self):
        grid = Grid(
            [
                ["姓名", "11-01", "11-02", "11-03"],
                ["张三", 12, 18, 21],
                ["李四", 7, 9, 11],
            ]
        )
        pos = locate_cell(grid, date(2026, 11, 3), "李四")
        self.assertEqual(pos, CellPosition(2, 3, "matrix"))
        self.assertEqual(pos.a1(), "D3")

    def test_header_below_title_row(self):
        grid = Grid(
            [
                ["2026年11月外呼统计", None, None],
                ["姓名", "1日", "2日", "3日"],
                ["张三", 12, 18, 21],
            ]
        )
        self.assertEqual(
            locate_cell(grid, date(2026, 11, 2), "张三"),
            CellPosition(2, 2, "matrix"),
        )

    def test_day_number_headers(self):
        header = ["姓名"] + [str(day) for day in range(1, 31)]
        row = ["张三"] + [day * 2 for day in range(1, 31)]
        grid = Grid([header, row])
        self.assertEqual(
            locate_cell(grid, date(2026, 11, 25), "张三"),
            CellPosition(1, 25, "matrix"),
        )

    def test_missing_person(self):
        grid = Grid([["姓名", "11-01"], ["张三", 1]])
        with self.assertRaises(PersonNotFound):
            locate_cell(grid, date(2026, 11, 1), "李四")

    def test_missing_date(self):
        grid = Grid([["姓名", "11-01"], ["张三", 1]])
        with self.assertRaises(DateNotFound):
            locate_cell(grid, date(2026, 11, 2), "张三")


class LongLayoutTests(unittest.TestCase):
    def test_real_monthly_sheet_shape(self):
        # Mirrors 吴海娟 / 谢志成 sheets: A=名字, B=日期 serial, AG=外呼量/电话量.
        header = ["名字", "日期"] + [""] * 30 + ["外呼量"]
        rows = [header]
        for day in range(1, 31):
            row = ["吴海娟", 46326 + day] + [""] * 30 + [day * 3]
            rows.append(row)
        grid = Grid(rows)

        pos = locate_cell(grid, date(2026, 11, 3), "吴海娟")
        self.assertEqual(pos, CellPosition(3, 32, "long"))
        self.assertEqual(pos.a1(), "AG4")
        self.assertEqual(grid.cell(pos.row, pos.column), 9)

    def test_phone_metric_alias(self):
        grid = Grid(
            [
                ["名字", "日期", "电话量"],
                ["谢志成", "2026-11-03", 42],
            ]
        )
        self.assertEqual(
            locate_cell(grid, date(2026, 11, 3), "谢志成"),
            CellPosition(1, 2, "long"),
        )

    def test_person_present_but_date_missing(self):
        grid = Grid(
            [
                ["名字", "日期", "外呼量"],
                ["吴海娟", "2026-11-01", 3],
            ]
        )
        with self.assertRaises(DateNotFound):
            locate_cell(grid, date(2026, 11, 2), "吴海娟")


class TransposedLayoutTests(unittest.TestCase):
    def test_dates_rows_people_columns(self):
        grid = Grid(
            [
                ["姓名", "张三", "李四"],
                ["11-01", 12, 7],
                ["11-02", 18, 9],
                ["11-03", 21, 11],
                ["11-04", 22, 13],
                ["11-05", 25, 15],
            ]
        )
        self.assertEqual(
            locate_cell(grid, date(2026, 11, 3), "李四"),
            CellPosition(3, 2, "transposed"),
        )

    def test_does_not_misread_people_rows_as_transposed(self):
        # This is the real table shape: row 2 is the header, row 3 is data.
        header = ["名字", "日期"] + [""] * 30 + ["外呼量"]
        rows = [header, ["吴海娟", 46327] + [""] * 30 + [1]]
        grid = Grid(rows)
        self.assertEqual(
            locate_cell(grid, date(2026, 11, 1), "吴海娟"),
            CellPosition(1, 32, "long"),
        )


class EmptyGridTests(unittest.TestCase):
    def test_empty(self):
        with self.assertRaises(EmptyGrid):
            locate_cell(Grid([]), date(2026, 11, 1), "张三")


if __name__ == "__main__":
    unittest.main()
