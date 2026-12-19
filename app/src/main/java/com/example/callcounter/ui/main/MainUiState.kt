package com.example.callcounter.ui.main

import com.example.callcounter.data.model.CallDayStats
import com.example.callcounter.data.model.CallStats
import com.example.callcounter.data.model.ScopeOverview
import com.example.callcounter.data.prefs.UserSettings
import com.example.callcounter.domain.StatsViewMode

/** 一次性渲染所需的全部状态，Activity 只负责映射到 View。 */
data class MainUiState(
    val mode: StatsViewMode = StatsViewMode.DAY,
    val loading: Boolean = false,
    val summary: CallStats = CallStats(),
    val daily: List<CallDayStats> = emptyList(),
    val settings: UserSettings = UserSettings(),
    val progressPercent: Int = 0,
    val updatedDate: String = "",
    val scopeOverview: ScopeOverviewUiState = ScopeOverviewUiState()
)

/** 角色电话量卡片状态：仅绑定账号为店长/主管时 visible=true。 */
data class ScopeOverviewUiState(
    val visible: Boolean = false,
    val loading: Boolean = false,
    val data: ScopeOverview? = null,
    val stale: Boolean = false,
    val error: String = "",
    val errorCode: String = ""
)
