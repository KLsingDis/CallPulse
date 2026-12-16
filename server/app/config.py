from __future__ import annotations

from functools import lru_cache

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    """Runtime configuration. Every value can be supplied through .env."""

    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
        case_sensitive=False,
    )

    # HTTP API
    report_token: str = ""
    # Per-person / per-device tokens: "token1:张三,token2:李四".
    # When configured, the legacy shared REPORT_TOKEN is rejected unless
    # ALLOW_SHARED_REPORT_TOKEN=true.
    report_tokens: str = ""
    allow_shared_report_token: bool = False
    admin_token: str = ""
    admin_ip_allowlist: str = ""
    database_path: str = "data/callpulse.db"
    timezone: str = "Asia/Shanghai"
    sync_interval_seconds: int = 60
    reconcile_hour: int = 21
    reconcile_minute: int = 0
    request_timeout_seconds: float = 20.0

    # Request guards
    max_body_bytes: int = 16384
    rate_limit_per_minute: int = 60
    rate_limit_burst: int = 20

    # Feishu credentials
    feishu_app_id: str = ""
    feishu_app_secret: str = ""
    feishu_api_base: str = "https://open.feishu.cn/open-apis"

    # Which wiki document to write to.
    # The report date's month decides the document, so a new December document
    # is picked up as soon as it exists, even if it was created on Nov 25.
    # Infrastructure identifiers must be supplied through .env, never committed.
    feishu_wiki_space_id: str = ""
    feishu_wiki_parent_node_token: str = ""
    feishu_wiki_node_token: str = ""  # optional bootstrap token of any monthly doc
    feishu_doc_title_regex: str = r"(?P<year>[0-9]{4})年(?P<month>[0-9]{1,2})月"
    feishu_spreadsheet_token: str = ""  # fixed override, useful for testing
    feishu_targets_file: str = (
        ""  # optional JSON registry shaped like claw/config/feishu_targets.json
    )

    # Feishu bot event subscription (im.message.receive_v1).
    # Disabled by default: group-bot messages cannot prove the sender's identity
    # and must not be used as a trusted data-ingestion channel.
    feishu_bot_ingest_enabled: bool = False
    feishu_verification_token: str = ""
    feishu_encrypt_key: str = ""
    feishu_bot_chat_id: str = ""
    feishu_bot_prefix: str = "[callpulse]"
    feishu_bot_allow_user: bool = False

    # Which cell to write.
    feishu_metric_headers: str = "外呼量,电话量"
    feishu_grid_range: str = "A1:AZ120"
    feishu_layout: str = "auto"
    feishu_header_row: str = "auto"
    feishu_name_column: str = "auto"
    feishu_sheet_name: str = ""

    # Alerts
    feishu_alert_webhook: str = ""
    feishu_alert_min_interval_seconds: int = 1800

    @property
    def metric_headers(self) -> list[str]:
        return [
            item.strip()
            for item in self.feishu_metric_headers.split(",")
            if item.strip()
        ]

    @property
    def report_token_bindings(self) -> dict[str, str]:
        """Parse REPORT_TOKENS into {token: person} pairs."""
        bindings: dict[str, str] = {}
        for raw in self.report_tokens.split(","):
            item = raw.strip()
            if not item or ":" not in item:
                continue
            token, person = item.split(":", 1)
            token = token.strip()
            person = person.strip()
            if token and person:
                bindings[token] = person
        return bindings

    @property
    def admin_ip_allowlist_entries(self) -> set[str]:
        return {
            item.strip() for item in self.admin_ip_allowlist.split(",") if item.strip()
        }

    @property
    def write_auth_configured(self) -> bool:
        return bool(self.report_token or self.report_token_bindings)

    @property
    def is_configured(self) -> bool:
        return bool(
            self.feishu_app_id
            and self.feishu_app_secret
            and (self.feishu_spreadsheet_token or self.feishu_wiki_space_id)
        )


@lru_cache
def get_settings() -> Settings:
    return Settings()
