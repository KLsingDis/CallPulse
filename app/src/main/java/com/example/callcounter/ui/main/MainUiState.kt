package com.example.callcounter.ui.main

import com.example.callcounter.data.model.CallDayStats
import com.example.callcounter.data.model.CallStats
import com.example.callcounter.data.prefs.UserSettings
import com.example.callcounter.domain.StatsViewMode

/** 一次渲染所需的全部信息，Activity 只负责把它映射到 View。 */
data class MainUiState(
    val mode: StatsViewMode = StatsViewMode.DAY,
    val loading: Boolean = false,
    val summary: CallStats = CallStats(),
    val daily: List<CallDayStats> = emptyList(),
    val settings: UserSettings = UserSettings(),
    val progressPercent: Int = 0,
    val updatedDate: String = ""
)
