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

    private val _events = Channel<MainUiEvent>(Channel.BUFFERED)
    val events: Flow<MainUiEvent> = _events.receiveAsFlow()

    private var refreshJob: Job? = null

    init {
        ensureDailyReset()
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

    fun saveTarget(rawTarget: String) {
        val target = rawTarget.trim().toIntOrNull()
            ?.takeIf { it > 0 }
            ?: UserSettings.DEFAULT_TARGET
        val settings = settingsStore.settings.copy(targetCount = target)
        settingsStore.settings = settings
        _state.update { state ->
            state.copy(
                settings = settings,
                progressPercent = progressPercent(state.mode, state.summary.total, target)
            )
        }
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
