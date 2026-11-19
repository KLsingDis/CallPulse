package com.example.callcounter.util

import android.content.Context
import android.content.SharedPreferences
import com.example.callcounter.data.prefs.UserSettings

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

    fun resetDaily(date: String) {
        prefs.edit()
            .putBoolean(KEY_REMINDED_TODAY, false)
            .putString(KEY_LAST_DATE, date)
            .apply()
    }
}
