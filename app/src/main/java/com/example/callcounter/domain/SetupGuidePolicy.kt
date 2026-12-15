package com.example.callcounter.domain

object PhoneNumber {
    private val MAINLAND_MOBILE = Regex("^1\\d{10}$")

    fun normalize(raw: String): String = raw.trim().filter { it.isDigit() }

    fun isValid(raw: String): Boolean = MAINLAND_MOBILE.matches(normalize(raw))
}

enum class SetupGuideMode {
    FULL_GUIDE,
    UPDATE_NEEDS_ACTION,
    UPDATE_SUMMARY,
    NONE
}

data class SetupState(
    val lastSeenVersionCode: Int,
    val currentVersionCode: Int,
    val bound: Boolean,
    val hasCallLogPermission: Boolean,
    val scheduled: Boolean
)

object SetupGuidePolicy {

    fun modeFor(state: SetupState): SetupGuideMode {
        if (state.lastSeenVersionCode == 0) {
            return SetupGuideMode.FULL_GUIDE
        }
        if (state.lastSeenVersionCode == state.currentVersionCode) {
            return SetupGuideMode.NONE
        }
        val needsAction = !state.bound || !state.hasCallLogPermission || !state.scheduled
        return if (needsAction) SetupGuideMode.UPDATE_NEEDS_ACTION else SetupGuideMode.UPDATE_SUMMARY
    }
}
