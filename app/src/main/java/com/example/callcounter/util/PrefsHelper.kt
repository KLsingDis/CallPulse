package com.example.callcounter.util

import android.content.Context
import android.content.SharedPreferences
import com.example.callcounter.data.model.AppUpdateInfo
import com.example.callcounter.data.model.ReportPayload
import com.example.callcounter.data.prefs.UserSettings
import com.example.callcounter.domain.ReportSlots
import org.json.JSONArray

class PrefsHelper(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS_NAME = "call_counter_prefs"
        private const val KEY_TARGET = "target_count"
        private const val KEY_DEDUP_MINUTES = "dedup_minutes"
        private const val KEY_FILTER_SHORT = "filter_short"
        private const val KEY_REMINDED_TODAY = "reminded_today"
        private const val KEY_LAST_DATE = "last_date"
        private const val KEY_ONBOARDING_SEEN = "onboarding_seen"
        private const val KEY_CALL_LOG_ASKED = "call_log_permission_asked"
        private const val KEY_NOTIFICATION_ASKED = "notification_permission_asked"
        private const val KEY_REPORT_ENABLED = "report_enabled"
        private const val KEY_REPORT_MODE = "report_mode"
        private const val KEY_PERSON_NAME = "report_person_name"
        private const val KEY_SERVER_URL = "report_server_url"
        private const val KEY_REPORT_TOKEN_LEGACY = "report_token"
        private const val KEY_REPORT_TOKEN_ENC = "report_token_enc"
        private const val KEY_DEVICE_TOKEN_ENC = "device_token_enc"
        private const val KEY_LAST_CONFIG_REFRESH_DATE = "last_config_refresh_date"
        private const val KEY_LAST_REPORT_CODE = "last_report_code"
        private const val KEY_BOT_WEBHOOK_LEGACY = "report_bot_webhook_url"
        private const val KEY_BOT_WEBHOOK_ENC = "report_bot_webhook_url_enc"
        private const val KEY_LAST_REPORT_STATUS = "last_report_status"
        private const val KEY_LAST_REPORT_TIME = "last_report_time"
        private const val KEY_PENDING_REPORTS = "pending_reports"
        private const val KEY_REPORT_TIMES = "report_times"
        private const val KEY_WORK_START = "report_work_start"
        private const val KEY_WORK_END = "report_work_end"
        private const val KEY_ONLY_WORK_HOURS = "report_only_work_hours"
        private const val KEY_SCHEDULED_SLOTS = "report_scheduled_slots"
        private const val KEY_BOUND_PHONE_LEGACY = "bound_phone"
        private const val KEY_BOUND_PHONE_ENC = "bound_phone_enc"
        private const val KEY_BOUND_USERNAME = "bound_username"
        private const val KEY_BOUND_DISPLAY_NAME = "bound_display_name"
        private const val KEY_BOUND_STORE_NAME = "bound_store_name"
        private const val KEY_BOUND_ROLE = "bound_role"
        private const val KEY_BOUND_ROLE_LABEL = "bound_role_label"
        private const val KEY_OVERVIEW_CACHE_DATE = "scope_overview_cache_date"
        private const val KEY_OVERVIEW_CACHE_JSON = "scope_overview_cache_json"
        private const val KEY_OVERVIEW_CACHE_AT = "scope_overview_cache_at"
        private const val KEY_LAST_SEEN_VERSION_CODE = "last_seen_version_code"
        private const val KEY_LAST_UPDATE_CHECK_AT = "last_update_check_at"
        private const val KEY_UPDATE_DISMISSED_CODE = "update_dismissed_version_code"
        private const val KEY_UPDATE_DISMISSED_DATE = "update_dismissed_date"
        private const val KEY_CACHED_APP_UPDATE = "cached_app_update_json"
        private const val KEY_SLOT_SUCCESS_PREFIX = "slot_success_"

        const val MODE_SERVER = "server"
        const val MODE_BOT = "bot"

        /**
         * 不内置任何服务器地址或令牌，密钥通过构建期配置注入，不得写入仓库。
         */
        const val DEFAULT_SERVER_URL = ""
        const val DEFAULT_REPORT_TOKEN = ""
        const val DEFAULT_DEDUP_MINUTES = UserSettings.DEFAULT_DEDUP_MINUTES
    }

    var targetCount: Int
        get() = prefs.getInt(KEY_TARGET, UserSettings.DEFAULT_TARGET)
        set(value) = prefs.edit().putInt(KEY_TARGET, value).apply()

    var dedupMinutes: Int
        get() = prefs.getInt(KEY_DEDUP_MINUTES, DEFAULT_DEDUP_MINUTES)
        set(value) = prefs.edit().putInt(KEY_DEDUP_MINUTES, value).apply()

    var filterShortNumber: Boolean
        get() = prefs.getBoolean(KEY_FILTER_SHORT, true)
        set(value) = prefs.edit().putBoolean(KEY_FILTER_SHORT, value).apply()

    var remindedToday: Boolean
        get() = prefs.getBoolean(KEY_REMINDED_TODAY, false)
        set(value) = prefs.edit().putBoolean(KEY_REMINDED_TODAY, value).apply()

    var lastDate: String
        get() = prefs.getString(KEY_LAST_DATE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_DATE, value).apply()

    var onboardingSeen: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDING_SEEN, false)
        set(value) = prefs.edit().putBoolean(KEY_ONBOARDING_SEEN, value).apply()

    var callLogPermissionAsked: Boolean
        get() = prefs.getBoolean(KEY_CALL_LOG_ASKED, false)
        set(value) = prefs.edit().putBoolean(KEY_CALL_LOG_ASKED, value).apply()

    var notificationPermissionAsked: Boolean
        get() = prefs.getBoolean(KEY_NOTIFICATION_ASKED, false)
        set(value) = prefs.edit().putBoolean(KEY_NOTIFICATION_ASKED, value).apply()

    var reportEnabled: Boolean
        get() = prefs.getBoolean(KEY_REPORT_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_REPORT_ENABLED, value).apply()

    var reportMode: String
        get() = prefs.getString(KEY_REPORT_MODE, MODE_SERVER) ?: MODE_SERVER
        set(value) = prefs.edit().putString(KEY_REPORT_MODE, value).apply()

    var personName: String
        get() = prefs.getString(KEY_PERSON_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_PERSON_NAME, value).apply()

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL
        set(value) = prefs.edit().putString(KEY_SERVER_URL, value).apply()

    var reportToken: String
        get() = getSecret(KEY_REPORT_TOKEN_ENC, KEY_REPORT_TOKEN_LEGACY, DEFAULT_REPORT_TOKEN)
        set(value) = setSecret(KEY_REPORT_TOKEN_ENC, KEY_REPORT_TOKEN_LEGACY, value)

    var botWebhookUrl: String
        get() = getSecret(KEY_BOT_WEBHOOK_ENC, KEY_BOT_WEBHOOK_LEGACY, "")
        set(value) = setSecret(KEY_BOT_WEBHOOK_ENC, KEY_BOT_WEBHOOK_LEGACY, value)

    /** 设备级凭证（SaaS 未来下发；优先于共享应用 key 使用）。 */
    var deviceToken: String
        get() = getSecret(KEY_DEVICE_TOKEN_ENC, "", "")
        set(value) = setSecret(KEY_DEVICE_TOKEN_ENC, "", value)

    var lastConfigRefreshDate: String
        get() = prefs.getString(KEY_LAST_CONFIG_REFRESH_DATE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_CONFIG_REFRESH_DATE, value).apply()

    var lastReportCode: String
        get() = prefs.getString(KEY_LAST_REPORT_CODE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_REPORT_CODE, value).apply()

    private fun getSecret(encKey: String, legacyKey: String, default: String): String {
        val stored = prefs.getString(encKey, null)
        if (stored != null) return SecretCipher.decrypt(stored)
        val legacy = prefs.getString(legacyKey, default) ?: default
        if (legacy.isNotEmpty()) {
            val encrypted = runCatching { SecretCipher.encrypt(legacy) }.getOrNull()
            if (encrypted != null) {
                prefs.edit()
                    .putString(encKey, encrypted)
                    .remove(legacyKey)
                    .apply()
            }
        }
        return legacy
    }

    private fun setSecret(encKey: String, legacyKey: String, value: String) {
        val stored = runCatching { SecretCipher.encrypt(value) }.getOrElse { value }
        prefs.edit()
            .putString(encKey, stored)
            .remove(legacyKey)
            .apply()
    }

    var lastReportStatus: String
        get() = prefs.getString(KEY_LAST_REPORT_STATUS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_REPORT_STATUS, value).apply()

    var lastReportTime: Long
        get() = prefs.getLong(KEY_LAST_REPORT_TIME, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_REPORT_TIME, value).apply()

    /** 绑定手机号（与 SaaS 系统账号关联的唯一输入项）。 */
    var boundPhone: String
        get() = getSecret(KEY_BOUND_PHONE_ENC, KEY_BOUND_PHONE_LEGACY, "")
        set(value) = setSecret(KEY_BOUND_PHONE_ENC, KEY_BOUND_PHONE_LEGACY, value)

    fun hasDeviceBinding(): Boolean =
        boundPhone.isNotBlank() && deviceToken.isNotBlank()

    var boundUsername: String
        get() = prefs.getString(KEY_BOUND_USERNAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_BOUND_USERNAME, value).apply()

    var boundDisplayName: String
        get() = prefs.getString(KEY_BOUND_DISPLAY_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_BOUND_DISPLAY_NAME, value).apply()

    var boundStoreName: String
        get() = prefs.getString(KEY_BOUND_STORE_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_BOUND_STORE_NAME, value).apply()

    /** 绑定账号角色（operations=店长 / supervisor=主管，其余不展示汇总卡）。 */
    var boundRole: String
        get() = prefs.getString(KEY_BOUND_ROLE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_BOUND_ROLE, value).apply()

    var boundRoleLabel: String
        get() = prefs.getString(KEY_BOUND_ROLE_LABEL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_BOUND_ROLE_LABEL, value).apply()

    var overviewCacheDate: String
        get() = prefs.getString(KEY_OVERVIEW_CACHE_DATE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_OVERVIEW_CACHE_DATE, value).apply()

    var overviewCacheJson: String
        get() = prefs.getString(KEY_OVERVIEW_CACHE_JSON, "") ?: ""
        set(value) = prefs.edit().putString(KEY_OVERVIEW_CACHE_JSON, value).apply()

    var overviewCacheFetchedAt: Long
        get() = prefs.getLong(KEY_OVERVIEW_CACHE_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_OVERVIEW_CACHE_AT, value).apply()

    fun saveOverviewCache(date: String, rawJson: String, fetchedAt: Long) {
        prefs.edit()
            .putString(KEY_OVERVIEW_CACHE_DATE, date)
            .putString(KEY_OVERVIEW_CACHE_JSON, rawJson)
            .putLong(KEY_OVERVIEW_CACHE_AT, fetchedAt)
            .apply()
    }

    fun clearOverviewCache() {
        prefs.edit()
            .remove(KEY_OVERVIEW_CACHE_DATE)
            .remove(KEY_OVERVIEW_CACHE_JSON)
            .remove(KEY_OVERVIEW_CACHE_AT)
            .apply()
    }

    var lastSeenVersionCode: Int
        get() = prefs.getInt(KEY_LAST_SEEN_VERSION_CODE, 0)
        set(value) = prefs.edit().putInt(KEY_LAST_SEEN_VERSION_CODE, value).apply()

    /** 上报节点，逗号分隔的 "HH:mm"，默认 11:00,15:00,18:00。 */
    var reportTimes: String
        get() = prefs.getString(KEY_REPORT_TIMES, ReportSlots.DEFAULT_SLOTS)
            ?: ReportSlots.DEFAULT_SLOTS
        set(value) = prefs.edit().putString(KEY_REPORT_TIMES, value).apply()

    /** 工作时段起，默认 09:30。 */
    var workStart: String
        get() = prefs.getString(KEY_WORK_START, ReportSlots.DEFAULT_START)
            ?: ReportSlots.DEFAULT_START
        set(value) = prefs.edit().putString(KEY_WORK_START, value).apply()

    /** 工作时段止，默认 18:30。 */
    var workEnd: String
        get() = prefs.getString(KEY_WORK_END, ReportSlots.DEFAULT_END)
            ?: ReportSlots.DEFAULT_END
        set(value) = prefs.edit().putString(KEY_WORK_END, value).apply()

    var onlyWorkHours: Boolean
        get() = prefs.getBoolean(KEY_ONLY_WORK_HOURS, false)
        set(value) = prefs.edit().putBoolean(KEY_ONLY_WORK_HOURS, value).apply()

    var lastUpdateCheckAt: Long
        get() = prefs.getLong(KEY_LAST_UPDATE_CHECK_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_UPDATE_CHECK_AT, value).apply()

    var updateDismissedVersionCode: Int
        get() = prefs.getInt(KEY_UPDATE_DISMISSED_CODE, 0)
        set(value) = prefs.edit().putInt(KEY_UPDATE_DISMISSED_CODE, value).apply()

    var updateDismissedDate: String
        get() = prefs.getString(KEY_UPDATE_DISMISSED_DATE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_UPDATE_DISMISSED_DATE, value).apply()

    var cachedAppUpdate: AppUpdateInfo?
        get() = AppUpdateInfo.fromJsonString(prefs.getString(KEY_CACHED_APP_UPDATE, "") ?: "")
        set(value) {
            if (value == null) {
                prefs.edit().remove(KEY_CACHED_APP_UPDATE).apply()
            } else {
                prefs.edit().putString(KEY_CACHED_APP_UPDATE, value.toJsonString()).apply()
            }
        }

    /**
     * 上一次真正排进 AlarmManager / WorkManager 的时隙。
     * 改节点时用于撤销旧节点，避免残留。
     */
    var scheduledSlots: String
        get() = prefs.getString(KEY_SCHEDULED_SLOTS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SCHEDULED_SLOTS, value).apply()

    fun resetDaily(date: String) {
        prefs.edit()
            .putBoolean(KEY_REMINDED_TODAY, false)
            .putString(KEY_LAST_DATE, date)
            .apply()
    }

    /** 应用绑定接口返回的节点/工作时段配置。 */
    fun applyUploadConfig(
        slots: List<String>,
        workStart: String,
        workEnd: String,
        onlyWorkHours: Boolean
    ) {
        val parsed = ReportSlots.parse(slots.joinToString(","))
            .ifEmpty { ReportSlots.parse(ReportSlots.DEFAULT_SLOTS) }
        reportTimes = ReportSlots.serialize(parsed)
        this.workStart = ReportSlots.parseOne(workStart)?.label ?: ReportSlots.DEFAULT_START
        this.workEnd = ReportSlots.parseOne(workEnd)?.label ?: ReportSlots.DEFAULT_END
        this.onlyWorkHours = onlyWorkHours
    }

    /** 重新绑定账号时清空旧账号当日上报进度、待发队列与角色电话量缓存。 */
    fun resetUploadStateAfterBind() {
        val edits = prefs.edit()
            .remove(KEY_PENDING_REPORTS)
            .remove(KEY_LAST_REPORT_STATUS)
            .remove(KEY_LAST_REPORT_CODE)
            .remove(KEY_BOUND_ROLE)
            .remove(KEY_BOUND_ROLE_LABEL)
            .remove(KEY_OVERVIEW_CACHE_DATE)
            .remove(KEY_OVERVIEW_CACHE_JSON)
            .remove(KEY_OVERVIEW_CACHE_AT)
        prefs.all.keys
            .filter { it.startsWith(KEY_SLOT_SUCCESS_PREFIX) }
            .forEach { edits.remove(it) }
        edits.apply()
    }

    fun markSlotSuccess(slot: String, date: String) {
        // 带时间戳的新格式：升级后会自然作废旧版仅存日期的完成标记。
        // 旧版曾把未来时隙提前标成今日完成，导致真正到点时被跳过；新版本
        // 首次运行会把这些旧标记视为未完成并按最新已到点节点补报一次。
        prefs.edit()
            .putString(KEY_SLOT_SUCCESS_PREFIX + slot, "$date|${System.currentTimeMillis()}")
            .apply()
    }

    fun isSlotDoneToday(slot: String, today: String): Boolean =
        (prefs.getString(KEY_SLOT_SUCCESS_PREFIX + slot, "") ?: "").startsWith("$today|")

    /**
     * 清理非今天的待补发记录，返回被清理的条数。
     * 仅上传今日数据：升级遗留或跨零点的历史记录直接丢弃，绝不发送。
     */
    @Synchronized
    fun purgePendingExcept(today: String): Int {
        val array = JSONArray(pendingReportsRaw)
        val kept = JSONArray()
        var removed = 0
        for (index in 0 until array.length()) {
            val item = array.optString(index)
            val parsed = ReportPayload.fromJsonString(item)
            if (parsed != null && parsed.date == today) {
                kept.put(item)
            } else {
                removed++
            }
        }
        if (removed > 0) {
            prefs.edit().putString(KEY_PENDING_REPORTS, kept.toString()).apply()
        }
        return removed
    }

    @Synchronized
    fun enqueuePending(payload: ReportPayload) {
        val array = JSONArray(pendingReportsRaw)
        val kept = JSONArray()
        for (index in 0 until array.length()) {
            val item = array.optString(index)
            val parsed = ReportPayload.fromJsonString(item)
            if (parsed == null || parsed.date != payload.date || sameSlot(parsed, payload)) continue
            kept.put(item)
        }
        kept.put(payload.withoutPerson().toJsonString())
        prefs.edit().putString(KEY_PENDING_REPORTS, kept.toString()).apply()
    }

    private fun sameSlot(a: ReportPayload, b: ReportPayload): Boolean {
        if (a.date != b.date) return false
        if (a.slot.isEmpty() || b.slot.isEmpty()) return true
        return a.slot == b.slot
    }

    @Synchronized
    fun takePending(limit: Int = 10, today: String): List<ReportPayload> {
        val array = JSONArray(pendingReportsRaw)
        val result = mutableListOf<ReportPayload>()
        var index = 0
        while (index < array.length() && result.size < limit) {
            val parsed = ReportPayload.fromJsonString(array.optString(index))
            if (parsed != null && parsed.date == today) result.add(parsed)
            index++
        }
        return result
    }

    @Synchronized
    fun removePending(payload: ReportPayload) {
        val array = JSONArray(pendingReportsRaw)
        val kept = JSONArray()
        for (index in 0 until array.length()) {
            val item = array.optString(index)
            val parsed = ReportPayload.fromJsonString(item)
            if (parsed != null && sameSlot(parsed, payload)) continue
            kept.put(item)
        }
        prefs.edit().putString(KEY_PENDING_REPORTS, kept.toString()).apply()
    }

    @Synchronized
    fun pendingCount(): Int = JSONArray(pendingReportsRaw).length()

    private val pendingReportsRaw: String
        get() = prefs.getString(KEY_PENDING_REPORTS, "[]") ?: "[]"
}
