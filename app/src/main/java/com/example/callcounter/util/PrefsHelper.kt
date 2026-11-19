package com.example.callcounter.util

import android.content.Context
import android.content.SharedPreferences
import com.example.callcounter.data.model.ReportPayload
import com.example.callcounter.data.prefs.UserSettings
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
        private const val KEY_REPORT_TOKEN = "report_token"
        private const val KEY_BOT_WEBHOOK_URL = "report_bot_webhook_url"
        private const val KEY_LAST_REPORT_STATUS = "last_report_status"
        private const val KEY_LAST_REPORT_TIME = "last_report_time"
        private const val KEY_PENDING_REPORTS = "pending_reports"

        const val MODE_SERVER = "server"
        const val MODE_BOT = "bot"
        const val DEFAULT_TARGET = UserSettings.DEFAULT_TARGET
        const val DEFAULT_DEDUP_MINUTES = UserSettings.DEFAULT_DEDUP_MINUTES
    }

    var targetCount: Int
        get() = prefs.getInt(KEY_TARGET, DEFAULT_TARGET)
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
        get() = prefs.getString(KEY_REPORT_MODE, MODE_BOT) ?: MODE_BOT
        set(value) = prefs.edit().putString(KEY_REPORT_MODE, value).apply()

    var personName: String
        get() = prefs.getString(KEY_PERSON_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_PERSON_NAME, value).apply()

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SERVER_URL, value).apply()

    var reportToken: String
        get() = prefs.getString(KEY_REPORT_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_REPORT_TOKEN, value).apply()

    var botWebhookUrl: String
        get() = prefs.getString(KEY_BOT_WEBHOOK_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_BOT_WEBHOOK_URL, value).apply()

    var lastReportStatus: String
        get() = prefs.getString(KEY_LAST_REPORT_STATUS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_REPORT_STATUS, value).apply()

    var lastReportTime: Long
        get() = prefs.getLong(KEY_LAST_REPORT_TIME, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_REPORT_TIME, value).apply()

    fun resetDaily(date: String) {
        prefs.edit()
            .putBoolean(KEY_REMINDED_TODAY, false)
            .putString(KEY_LAST_DATE, date)
            .apply()
    }

    @Synchronized
    fun enqueuePending(payload: ReportPayload) {
        val array = JSONArray(pendingReportsRaw)
        val kept = JSONArray()
        for (index in 0 until array.length()) {
            val item = array.optString(index)
            val parsed = ReportPayload.fromJsonString(item)
            if (parsed == null || parsed.date == payload.date) continue
            kept.put(item)
        }
        kept.put(payload.toJsonString())
        val trimmed = if (kept.length() > 60) {
            JSONArray().apply {
                for (index in kept.length() - 60 until kept.length()) put(kept.get(index))
            }
        } else {
            kept
        }
        prefs.edit().putString(KEY_PENDING_REPORTS, trimmed.toString()).apply()
    }

    @Synchronized
    fun takePending(limit: Int = 10): List<ReportPayload> {
        val array = JSONArray(pendingReportsRaw)
        val result = mutableListOf<ReportPayload>()
        var index = 0
        while (index < array.length() && result.size < limit) {
            val parsed = ReportPayload.fromJsonString(array.optString(index))
            if (parsed != null) result.add(parsed)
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
            if (parsed != null && parsed.date == payload.date) continue
            kept.put(item)
        }
        prefs.edit().putString(KEY_PENDING_REPORTS, kept.toString()).apply()
    }

    @Synchronized
    fun pendingCount(): Int = JSONArray(pendingReportsRaw).length()

    private val pendingReportsRaw: String
        get() = prefs.getString(KEY_PENDING_REPORTS, "[]") ?: "[]"
}
