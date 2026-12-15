-- CallPulse server schema (SQLite, WAL)
PRAGMA journal_mode = WAL;
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS schema_meta (
  key   TEXT PRIMARY KEY,
  value TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS companies (
  id               TEXT PRIMARY KEY,              -- A / B / demo
  name             TEXT NOT NULL,
  file_id          TEXT NOT NULL,                 -- 腾讯文档 fileId
  doc_url          TEXT,
  detail_sheet_id  TEXT NOT NULL,                 -- 明细表 sheetId
  detail_sheet_title TEXT NOT NULL DEFAULT '明细',
  daily_prefix     TEXT NOT NULL DEFAULT '日汇总-',
  configured_slots TEXT NOT NULL DEFAULT '12:00,17:50',
  invite_code      TEXT,                          -- 可选：注册邀请码
  enabled          INTEGER NOT NULL DEFAULT 1,
  created_at       TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS employees (
  id           TEXT PRIMARY KEY,
  company_id   TEXT NOT NULL REFERENCES companies(id),
  name         TEXT NOT NULL,
  employee_no  TEXT,
  device_id    TEXT NOT NULL,
  status       TEXT NOT NULL DEFAULT 'active',    -- active / disabled
  target       INTEGER NOT NULL DEFAULT 50,
  created_at   TEXT NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_employees_device ON employees(device_id);
CREATE UNIQUE INDEX IF NOT EXISTS idx_employees_name
  ON employees(company_id, name, COALESCE(employee_no, ''));

CREATE TABLE IF NOT EXISTS uploads (
  client_id     TEXT PRIMARY KEY,
  employee_id   TEXT NOT NULL REFERENCES employees(id),
  date          TEXT NOT NULL,                    -- yyyy-MM-dd
  slot          TEXT NOT NULL,                    -- HH:mm / manual / 补传
  captured_at   TEXT NOT NULL,                    -- ISO8601 with offset
  outgoing      INTEGER NOT NULL,
  incoming      INTEGER NOT NULL,
  duration_sec  INTEGER NOT NULL,
  connected     INTEGER NOT NULL,
  dedup_minutes INTEGER NOT NULL,
  filter_short  INTEGER NOT NULL,
  status        TEXT NOT NULL DEFAULT 'pending',  -- pending / queued / rejected
  reject_reason TEXT,
  created_at    TEXT NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_uploads_emp_slot ON uploads(employee_id, date, slot);

CREATE TABLE IF NOT EXISTS daily_summary (
  employee_id      TEXT NOT NULL REFERENCES employees(id),
  date             TEXT NOT NULL,
  outgoing         INTEGER NOT NULL,
  incoming         INTEGER NOT NULL,
  duration_sec     INTEGER NOT NULL,
  connected        INTEGER NOT NULL,
  last_captured_at TEXT NOT NULL,
  upload_count     INTEGER NOT NULL,
  abnormal         TEXT,
  updated_at       TEXT NOT NULL,
  PRIMARY KEY(employee_id, date)
);

CREATE TABLE IF NOT EXISTS write_queue (
  id            INTEGER PRIMARY KEY AUTOINCREMENT,
  company_id    TEXT NOT NULL REFERENCES companies(id),
  target        TEXT NOT NULL,                    -- detail / daily
  sheet_title   TEXT NOT NULL,
  payload       TEXT NOT NULL,                    -- JSON array of typed cells
  dedupe_key    TEXT NOT NULL UNIQUE,             -- detail:<client_id> / daily:<emp>:<date>
  status        TEXT NOT NULL DEFAULT 'pending',  -- pending / done / failed
  attempts      INTEGER NOT NULL DEFAULT 0,
  next_retry_at TEXT,
  last_error    TEXT,
  created_at    TEXT NOT NULL,
  updated_at    TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_queue_pending ON write_queue(status, next_retry_at, id);
CREATE INDEX IF NOT EXISTS idx_queue_daily
  ON write_queue(status, target, company_id, sheet_title);

CREATE TABLE IF NOT EXISTS doc_cursor (
  company_id  TEXT NOT NULL REFERENCES companies(id),
  sheet_title TEXT NOT NULL,
  next_row    INTEGER NOT NULL,                   -- 0-based
  updated_at  TEXT NOT NULL,
  PRIMARY KEY(company_id, sheet_title)
);

CREATE TABLE IF NOT EXISTS daily_row_map (
  employee_id TEXT NOT NULL REFERENCES employees(id),
  date        TEXT NOT NULL,
  company_id  TEXT NOT NULL,
  sheet_title TEXT NOT NULL,
  row_index   INTEGER NOT NULL,                    -- 0-based
  updated_at  TEXT NOT NULL,
  PRIMARY KEY(employee_id, date)
);

CREATE TABLE IF NOT EXISTS company_sheets (
  company_id TEXT NOT NULL REFERENCES companies(id),
  title      TEXT NOT NULL,
  sheet_id   TEXT NOT NULL,
  kind       TEXT NOT NULL,                        -- daily / other
  created_at TEXT NOT NULL,
  PRIMARY KEY(company_id, title)
);

CREATE TABLE IF NOT EXISTS doc_tokens (
  id            INTEGER PRIMARY KEY CHECK (id = 1),
  access_token  TEXT NOT NULL,
  refresh_token TEXT NOT NULL,
  open_id       TEXT NOT NULL,
  expires_at    TEXT NOT NULL,
  updated_at    TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS audit_log (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  actor      TEXT NOT NULL,
  action     TEXT NOT NULL,
  detail     TEXT,
  created_at TEXT NOT NULL
);
