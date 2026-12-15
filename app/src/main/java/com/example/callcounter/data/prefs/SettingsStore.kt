package com.example.callcounter.data.prefs

import com.example.callcounter.domain.ReportSlots
import com.example.callcounter.util.PrefsHelper

/** 固定统计口径（UI 不再暴露配置入口，保留存储读取以兼容旧版本）。 */
data class UserSettings(
    val dedupMinutes: Int = DEFAULT_DEDUP_MINUTES,
    val filterShortNumbers: Boolean = true
) {
    companion object {
        const val DEFAULT_DEDUP_MINUTES = 5
    }
}

/** 设置与一次性状态的抽象，避免 ViewModel 直接依赖 SharedPreferences。 */
interface SettingsStore {
    var settings: UserSettings
    var callLogPermissionAsked: Boolean

    /** 统计时段（分钟数）；null = 不限（全天口径）。 */
    val reportWindow: Pair<Int, Int>?
}

class PrefsSettingsStore(private val prefs: PrefsHelper) : SettingsStore {

    override var settings: UserSettings
        get() = UserSettings(
            dedupMinutes = prefs.dedupMinutes,
            filterShortNumbers = prefs.filterShortNumber
        )
        set(value) {
            prefs.dedupMinutes = value.dedupMinutes
            prefs.filterShortNumber = value.filterShortNumbers
        }

    override var callLogPermissionAsked: Boolean
        get() = prefs.callLogPermissionAsked
        set(value) {
            prefs.callLogPermissionAsked = value
        }

    override val reportWindow: Pair<Int, Int>?
        get() {
            if (!prefs.onlyWorkHours) return null
            val (start, end) = ReportSlots.parseWindow(prefs.workStart, prefs.workEnd)
            return start to end
        }
}
