package com.example.callcounter.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.callcounter.data.prefs.SettingsStore
import com.example.callcounter.data.prefs.UserSettings
import com.example.callcounter.data.repo.StatsRepository
import com.example.callcounter.domain.CallLogRules
import com.example.callcounter.domain.StatsViewMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate

class MainViewModel(
    private val repository: StatsRepository,
    private val settingsStore: SettingsStore,
    private val clock: Clock = Clock.systemDefaultZone()
) : ViewModel() {

    private val _state = MutableStateFlow(MainUiState(settings = settingsStore.settings))
    val state: StateFlow<MainUiState> = _state.asStateFlow()

    private val _settings = MutableStateFlow(settingsStore.settings)
    val settings: StateFlow<UserSettings> = _settings.asStateFlow()

    private val _events = Channel<MainUiEvent>(Channel.BUFFERED)
    val events: Flow<MainUiEvent> = _events.receiveAsFlow()

    private var refreshJob: Job? = null

    init {
        ensureDailyReset()
    }

    val onboardingSeen: Boolean get() = settingsStore.onboardingSeen

    fun markOnboardingSeen() {
        settingsStore.onboardingSeen = true
    }

    fun selectMode(mode: StatsViewMode) {
        if (_state.value.mode == mode) return
        _state.update { it.copy(mode = mode, daily = emptyList(), progressPercent = 0) }
        refresh()
    }

    fun refresh() {
        ensureDailyReset()
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            val mode = _state.value.mode
            val settings = settingsStore.settings
            // 界面数字必须与上报口径一致：时段开着就按工作时段统计，
            // 否则卡片显示全天数、上报的却是工作时段数，用户会以为少算了。
            val window = settingsStore.reportWindow
            runCatching {
                repository.loadReport(
                    mode,
                    settings.toRules(window?.first, window?.second)
                )
            }
                .onSuccess { report ->
                    val total = report.summary.total
                    _state.update {
                        it.copy(
                            loading = false,
                            summary = report.summary,
                            daily = report.daily,
                            settings = settings,
                            progressPercent = progressPercent(mode, total, settings.targetCount),
                            updatedDate = todayString()
                        )
                    }
                    if (mode == StatsViewMode.DAY) {
                        notifyTargetIfNeeded(total, settings.targetCount)
                    }
                }
                .onFailure {
                    _state.update { state -> state.copy(loading = false) }
                }
        }
    }

    fun saveSettings(rawTarget: String, rawDedupMinutes: String, filterShortNumbers: Boolean) {
        val settings = UserSettings(
            targetCount = rawTarget.trim().toIntOrNull()
                ?.takeIf { it > 0 }
                ?: UserSettings.DEFAULT_TARGET,
            dedupMinutes = rawDedupMinutes.trim().toIntOrNull()
                ?.takeIf { it >= 0 }
                ?: UserSettings.DEFAULT_DEDUP_MINUTES,
            filterShortNumbers = filterShortNumbers
        )
        settingsStore.settings = settings
        _settings.value = settings
        _state.update { it.copy(settings = settings) }
        _events.trySend(MainUiEvent.SettingsSaved)
        refresh()
    }

    private fun ensureDailyReset() {
        val today = todayString()
        if (settingsStore.lastDate != today) {
            settingsStore.resetDaily(today)
        }
    }

    private fun notifyTargetIfNeeded(total: Int, target: Int) {
        if (total < target || settingsStore.remindedToday) return
        settingsStore.remindedToday = true
        _events.trySend(MainUiEvent.TargetReached(total))
    }

    private fun progressPercent(mode: StatsViewMode, total: Int, target: Int): Int {
        if (mode != StatsViewMode.DAY || target <= 0) return 0
        return (total * 100 / target).coerceAtMost(100)
    }

    private fun todayString(): String = LocalDate.now(clock).toString()

    private fun UserSettings.toRules() = CallLogRules(
        dedupMinutes = dedupMinutes,
        filterShortNumbers = filterShortNumbers
    )

    /**
     * 统计口径的时段参数由 PrefsHelper 提供（不是 UserSettings）：
     * 时段属于「上报配置」而非「统计偏好」，两者在设置页也分属不同区块。
     * 这样界面上的数字与实际上报的数字始终一致。
     */
    private fun UserSettings.toRules(
        windowStart: Int?,
        windowEnd: Int?
    ) = CallLogRules(
        dedupMinutes = dedupMinutes,
        filterShortNumbers = filterShortNumbers,
        windowStartMinuteOfDay = windowStart,
        windowEndMinuteOfDay = windowEnd
    )

    companion object {
        fun factory(
            repository: StatsRepository,
            settingsStore: SettingsStore
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { MainViewModel(repository, settingsStore) }
        }
    }
}
