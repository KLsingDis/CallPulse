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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate

class MainViewModel(
    private val repository: StatsRepository,
    private val settingsStore: SettingsStore,
    private val clock: Clock = Clock.systemDefaultZone()
) : ViewModel() {

    private val _state = MutableStateFlow(MainUiState())
    val state: StateFlow<MainUiState> = _state.asStateFlow()

    private var refreshJob: Job? = null

    fun selectMode(mode: StatsViewMode) {
        if (_state.value.mode == mode) return
        _state.update { it.copy(mode = mode, daily = emptyList()) }
        refresh()
    }

    fun refresh() {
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
                    _state.update {
                        it.copy(
                            loading = false,
                            summary = report.summary,
                            daily = report.daily,
                            updatedDate = todayString()
                        )
                    }
                }
                .onFailure {
                    _state.update { state -> state.copy(loading = false) }
                }
        }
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
