from __future__ import annotations

import asyncio
import json
import tempfile
import unittest
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

from app.config import Settings
from app.db import Database
from app.models import ReportIn
from app.resolver import DocRef, DocResolver, extract_year_month, read_targets_file
from app.sync import Alerter, FeishuSyncer, choose_sheet, should_retry


class TitleTests(unittest.TestCase):
    def test_chinese_monthly_title(self):
        pattern = r"(?P<year>\d{4})\s*年\s*(?P<month>\d{1,2})\s*月"
        self.assertEqual(extract_year_month("2026年11月日报", pattern), (2026, 11))
        self.assertEqual(extract_year_month("2026年1月日报", pattern), (2026, 1))

    def test_other_title_styles(self):
        pattern = r"(?P<year>\d{4})\s*年\s*(?P<month>\d{1,2})\s*月"
        self.assertEqual(extract_year_month("2026-12 外呼统计", pattern), (2026, 12))
        self.assertEqual(extract_year_month("202612月报", pattern), (2026, 12))
        self.assertIsNone(extract_year_month("总表", pattern))


class RegistryFileTests(unittest.TestCase):
    def test_read_claw_registry(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "feishu_targets.json"
            path.write_text(
                json.dumps(
                    {
                        "active": "2026-11",
                        "targets": {
                            "2026-11": {
                                "spreadsheet_token": "Pu2hsMK0PheVPtto8KZczjqPnrd",
                                "sheet_id": "1ZDRSO",
                                "comment": "十一月",
                            }
                        },
                    }
                ),
                encoding="utf-8",
            )
            targets = read_targets_file(str(path))
            self.assertIn("2026-11", targets)
            self.assertEqual(
                targets["2026-11"]["spreadsheet_token"],
                "Pu2hsMK0PheVPtto8KZczjqPnrd",
            )


class SheetChoiceTests(unittest.TestCase):
    SHEETS = [
        {"sheet_id": "0BPhnA", "title": "总表"},
        {"sheet_id": "4nXIWn", "title": "谢志成"},
        {"sheet_id": "5okrIT", "title": "吴海娟"},
    ]

    def test_exact_person_sheet(self):
        self.assertEqual(choose_sheet(self.SHEETS, "吴海娟")["sheet_id"], "5okrIT")
        self.assertEqual(choose_sheet(self.SHEETS, "谢志成")["sheet_id"], "4nXIWn")

    def test_partial_person_sheet(self):
        sheets = [{"sheet_id": "x", "title": "吴海娟-11月"}]
        self.assertEqual(choose_sheet(sheets, "吴海娟")["sheet_id"], "x")

    def test_missing_person(self):
        with self.assertRaises(Exception):
            choose_sheet(self.SHEETS, "张三")


class RetryTests(unittest.TestCase):
    def test_first_attempt_immediate(self):
        self.assertTrue(should_retry({"sync_attempts": 0}, datetime.now(timezone.utc)))

    def test_backoff(self):
        now = datetime.now(timezone.utc)
        row = {
            "sync_attempts": 2,
            "last_sync_attempt": (now - timedelta(seconds=30)).isoformat(),
        }
        self.assertFalse(should_retry(row, now))
        row["last_sync_attempt"] = (now - timedelta(seconds=200)).isoformat()
        self.assertTrue(should_retry(row, now))


class DatabaseTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.db = Database(str(Path(self.tmp.name) / "test.db"))
        self.db.init()

    def tearDown(self):
        self.tmp.cleanup()

    def test_upsert_marks_pending_only_when_value_changes(self):
        report = ReportIn(person="张三", date=date(2026, 11, 3), outgoing=10)
        self.db.upsert_report(report)
        self.assertEqual(len(self.db.pending_for_date(report.date)), 1)

        self.db.mark_synced("张三", report.date)
        self.assertEqual(self.db.pending_for_date(report.date), [])

        self.db.upsert_report(report)
        self.assertEqual(self.db.pending_for_date(report.date), [])

        self.db.upsert_report(
            ReportIn(person="张三", date=date(2026, 11, 3), outgoing=11)
        )
        self.assertEqual(len(self.db.pending_for_date(report.date)), 1)

    def test_reset_synced(self):
        report = ReportIn(person="张三", date=date(2026, 11, 3), outgoing=10)
        self.db.upsert_report(report)
        self.db.mark_synced("张三", report.date)
        self.assertEqual(self.db.reset_synced(report.date), 1)
        self.assertEqual(len(self.db.pending_for_date(report.date)), 1)


class FakeWikiClient:
    def __init__(self, nodes):
        self.nodes = nodes
        self.resolved = []

    async def list_nodes(self, space_id, parent):
        return self.nodes

    async def get_node(self, token, obj_type="wiki"):
        return {"space_id": "space", "parent_node_token": "parent"}

    async def resolve_spreadsheet_token(self, token):
        self.resolved.append(token)
        return token

    async def query_sheets(self, token):
        return [
            {"sheet_id": "4nXIWn", "title": "谢志成"},
            {"sheet_id": "5okrIT", "title": "吴海娟"},
        ]


class MonthlyResolutionTests(unittest.TestCase):
    def test_picks_document_for_report_month(self):
        nodes = [
            {
                "title": "2026年11月日报",
                "obj_type": "sheet",
                "obj_token": "NOV",
                "node_create_time": "100",
            },
            {
                "title": "2026年12月日报",
                "obj_type": "sheet",
                "obj_token": "DEC",
                "node_create_time": "200",
            },
        ]
        settings = Settings(
            report_token="x",
            feishu_wiki_space_id="space",
            feishu_wiki_parent_node_token="parent",
        )
        with tempfile.TemporaryDirectory() as tmp:
            db = Database(str(Path(tmp) / "test.db"))
            db.init()
            resolver = DocResolver(settings, FakeWikiClient(nodes), db)

            nov = asyncio.run(resolver.resolve(date(2026, 11, 30)))
            dec = asyncio.run(resolver.resolve(date(2026, 12, 1)))
        self.assertEqual(nov.spreadsheet_token, "NOV")
        self.assertEqual(dec.spreadsheet_token, "DEC")


class FakeSyncerClient:
    def __init__(self, values):
        self.values = values
        self.writes = []

    async def query_sheets(self, token):
        return [
            {"sheet_id": "4nXIWn", "title": "谢志成"},
            {"sheet_id": "5okrIT", "title": "吴海娟"},
        ]

    async def read_values(self, token, range_):
        return self.values

    async def batch_update(self, token, value_ranges):
        self.writes.extend(value_ranges)
        return {"updatedCells": len(value_ranges)}

    async def send_alert(self, text):
        return None


class FakeResolver:
    async def resolve(self, day):
        return DocRef("2026-11", "SPREADSHEET", "2026年11月日报", "test")


class SyncEndToEndTests(unittest.TestCase):
    def test_writes_person_sheet_and_marks_synced(self):
        header = ["名字", "日期"] + [""] * 30 + ["外呼量"]
        rows = [header]
        for day in range(1, 31):
            rows.append(["吴海娟", 46326 + day] + [""] * 30 + [day])
        client = FakeSyncerClient(rows)

        with tempfile.TemporaryDirectory() as tmp:
            db = Database(str(Path(tmp) / "test.db"))
            db.init()
            db.upsert_report(
                ReportIn(person="吴海娟", date=date(2026, 11, 3), outgoing=99)
            )
            settings = Settings(report_token="x")
            syncer = FeishuSyncer(
                settings, db, client, FakeResolver(), Alerter(client, settings)
            )
            outcome = asyncio.run(syncer.sync_date(date(2026, 11, 3)))

            self.assertEqual(outcome.synced, 1)
            self.assertEqual(outcome.failed, 0)
            self.assertEqual(
                client.writes,
                [{"range": "5okrIT!AG4:AG4", "values": [[99]]}],
            )
            self.assertEqual(db.pending_for_date(date(2026, 11, 3)), [])


if __name__ == "__main__":
    unittest.main()
