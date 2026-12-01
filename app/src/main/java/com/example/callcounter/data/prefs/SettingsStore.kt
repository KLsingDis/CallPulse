package com.example.callcounter.data.prefs

import com.example.callcounter.domain.ReportSlots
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

    /**
     * 统计时段（分钟数）；null = 不限（全天口径）。
     *
     * 放在这里而不是 [UserSettings]：时段属于「上报配置」，与统计偏好分属
     * 设置页的两个区块，混进 UserSettings 会让两个区块的保存互相覆盖。
     */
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

    override val reportWindow: Pair<Int, Int>?
        get() {
            if (!prefs.onlyWorkHours) return null
            val (start, end) = ReportSlots.parseWindow(prefs.workStart, prefs.workEnd)
            return start to end
        }

    override fun resetDaily(date: String) = prefs.resetDaily(date)
}
