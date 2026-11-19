package com.example.callcounter.data.prefs

import com.example.callcounter.util.PrefsHelper

/** 用户可配置的统计口径。 */
data class UserSettings(
    val targetCount: Int = DEFAULT_TARGET,
    val dedupMinutes: Int = DEFAULT_DEDUP_MINUTES,
    val filterShortNumbers: Boolean = true
) {
    companion object {
        const val DEFAULT_TARGET = 50
        const val DEFAULT_DEDUP_MINUTES = 5
    }
}

/** 设置与一次性状态的抽象，避免 ViewModel 直接依赖 SharedPreferences。 */
interface SettingsStore {
    var settings: UserSettings
    var onboardingSeen: Boolean
    var remindedToday: Boolean
    var lastDate: String
    var callLogPermissionAsked: Boolean
    var notificationPermissionAsked: Boolean

    fun resetDaily(date: String)
}

class PrefsSettingsStore(private val prefs: PrefsHelper) : SettingsStore {

    override var settings: UserSettings
        get() = UserSettings(
            targetCount = prefs.targetCount,
            dedupMinutes = prefs.dedupMinutes,
            filterShortNumbers = prefs.filterShortNumber
        )
        set(value) {
            prefs.targetCount = value.targetCount
            prefs.dedupMinutes = value.dedupMinutes
            prefs.filterShortNumber = value.filterShortNumbers
        }

    override var onboardingSeen: Boolean
        get() = prefs.onboardingSeen
        set(value) {
            prefs.onboardingSeen = value
        }

    override var remindedToday: Boolean
        get() = prefs.remindedToday
        set(value) {
            prefs.remindedToday = value
        }

    override var lastDate: String
        get() = prefs.lastDate
        set(value) {
            prefs.lastDate = value
        }

    override var callLogPermissionAsked: Boolean
        get() = prefs.callLogPermissionAsked
        set(value) {
            prefs.callLogPermissionAsked = value
        }

    override var notificationPermissionAsked: Boolean
        get() = prefs.notificationPermissionAsked
        set(value) {
            prefs.notificationPermissionAsked = value
        }

    override fun resetDaily(date: String) = prefs.resetDaily(date)
}
