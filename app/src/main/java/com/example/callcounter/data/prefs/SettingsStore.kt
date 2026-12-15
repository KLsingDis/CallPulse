package com.example.callcounter.data.prefs

import com.example.callcounter.domain.ReportSlots
import com.example.callcounter.util.PrefsHelper

/** 用户可配置的统计口径：每日目标可改，其余口径保持固定默认值。 */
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
    var callLogPermissionAsked: Boolean
    var notificationPermissionAsked: Boolean
    var remindedToday: Boolean
    var lastDate: String

    /** 统计时段（分钟数）；null = 不限（全天口径）。 */
    val reportWindow: Pair<Int, Int>?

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

    override val reportWindow: Pair<Int, Int>?
        get() {
            if (!prefs.onlyWorkHours) return null
            val (start, end) = ReportSlots.parseWindow(prefs.workStart, prefs.workEnd)
            return start to end
        }

    override fun resetDaily(date: String) = prefs.resetDaily(date)
}
