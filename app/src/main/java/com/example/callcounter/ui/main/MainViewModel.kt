package com.example.callcounter.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.callcounter.data.prefs.SettingsStore
import com.example.callcounter.data.prefs.UserSettings
import com.example.callcounter.data.repo.NoOpScopeOverviewRepository
import com.example.callcounter.data.repo.ScopeOverviewOutcome
import com.example.callcounter.data.repo.ScopeOverviewRepository
import com.example.callcounter.data.repo.StatsRepository
import com.example.callcounter.domain.CallLogRules
import com.example.callcounter.domain.ScopeCardKind
import com.example.callcounter.domain.ScopeVolumePolicy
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
    private val clock: Clock = Clock.systemDefaultZone(),
    private val overviewRepository: ScopeOverviewRepository = NoOpScopeOverviewRepository
) : ViewModel() {

    private val _state = MutableStateFlow(MainUiState(settings = settingsStore.settings))
    val state: StateFlow<MainUiState> = _state.asStateFlow()

    private val _events = Channel<MainUiEvent>(Channel.BUFFERED)
    val events: Flow<MainUiEvent> = _events.receiveAsFlow()

    private var refreshJob: Job? = null
    private var overviewJob: Job? = null
    private var lastOverviewAttemptMs = 0L

    init {
        ensureDailyReset()
    }

    /**
     * 刷新角色电话量卡片（店长本店 / 主管小组）。
     * - 个人/管理账号（角色已知非店长主管）直接隐藏，不发请求；
     * - 旧绑定设备 boundRole 为空时也请求一次 /overview，由服务端返回角色，无需重新绑定；
     * - 前台 onResume 走 60 秒冷却；手动刷新 / 重试传 force=true；
     * - 请求失败时保留当日缓存并标 stale，不把旧数据伪装成最新。
     */
    fun refreshScopeOverview(force: Boolean = false) {
        if (!overviewRepository.isBound()) {
            _state.update { it.copy(scopeOverview = ScopeOverviewUiState()) }
            return
        }
        val role = overviewRepository.boundRole()
        val knownKind = ScopeVolumePolicy.cardKind(role)
        if (role.isNotBlank() && knownKind == ScopeCardKind.NONE) {
            _state.update { it.copy(scopeOverview = ScopeOverviewUiState(visible = false)) }
            return
        }
        val today = todayString()
        val cachedNow = if (knownKind != ScopeCardKind.NONE) {
            overviewRepository.loadCached(today)
        } else {
            null
        }
        // 换绑会清空磁盘缓存：内存里残留的旧账号数据不能继续当今日数据展示，
        // 同时绕过 60 秒冷却立即拉新账号的 /overview。
        val droppedStaleMemory = knownKind != ScopeCardKind.NONE &&
            cachedNow == null && _state.value.scopeOverview.data != null
        if (droppedStaleMemory) {
            _state.update {
                it.copy(
                    scopeOverview = it.scopeOverview.copy(
                        data = null,
                        stale = false,
                        error = "",
                        errorCode = ""
                    )
                )
            }
        }
        val now = clock.millis()
        val hasWarmData = cachedNow != null || _state.value.scopeOverview.data != null
        val cooling = lastOverviewAttemptMs > 0L &&
            now - lastOverviewAttemptMs < OVERVIEW_COOLDOWN_MS &&
            hasWarmData
        if (!force && cooling && !droppedStaleMemory) return
        lastOverviewAttemptMs = now

        overviewJob?.cancel()
        overviewJob = viewModelScope.launch {
            val cached = cachedNow
            if (knownKind != ScopeCardKind.NONE) {
                _state.update { state ->
                    state.copy(
                        scopeOverview = state.scopeOverview.copy(
                            visible = true,
                            loading = true,
                            data = cached?.overview ?: state.scopeOverview.data,
                            stale = false,
                            error = "",
                            errorCode = ""
                        )
                    )
                }
            } else {
                _state.update { it.copy(scopeOverview = it.scopeOverview.copy(loading = true)) }
            }

            val outcome = runCatching {
                overviewRepository.fetch(today)
            }.getOrElse { error ->
                ScopeOverviewOutcome(
                    success = false,
                    message = error.message ?: "加载失败",
                    code = "NETWORK_ERROR",
                    role = overviewRepository.boundRole()
                )
            }
            val effectiveRole = outcome.role.ifBlank { overviewRepository.boundRole() }
            val visible = ScopeVolumePolicy.cardKind(effectiveRole) != ScopeCardKind.NONE
            val snapshot = outcome.snapshot
            if (outcome.success && snapshot != null && visible) {
                _state.update {
                    it.copy(
                        scopeOverview = ScopeOverviewUiState(
                            visible = true,
                            loading = false,
                            data = snapshot.overview,
                            stale = false,
                            error = "",
                            errorCode = ""
                        )
                    )
                }
                return@launch
            }
            if (outcome.success && !visible) {
                _state.update { it.copy(scopeOverview = ScopeOverviewUiState(visible = false)) }
                return@launch
            }

            val current = _state.value.scopeOverview
            when {
                !visible && !current.visible -> {
                    _state.update {
                        it.copy(scopeOverview = ScopeOverviewUiState(visible = false, loading = false))
                    }
                }
                current.data != null -> {
                    _state.update {
                        it.copy(
                            scopeOverview = current.copy(
                                visible = true,
                                loading = false,
                                stale = true,
                                error = "",
                                errorCode = ""
                            )
                        )
                    }
                }
                else -> {
                    _state.update {
                        it.copy(
                            scopeOverview = ScopeOverviewUiState(
                                visible = true,
                                loading = false,
                                error = outcome.message.ifBlank { "加载失败" },
                                errorCode = outcome.code
                            )
                        )
                    }
                }
            }
        }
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
            lastOverviewAttemptMs = 0L
            _state.update { state ->
                if (state.scopeOverview.data == null) {
                    state
                } else {
                    state.copy(scopeOverview = ScopeOverviewUiState())
                }
            }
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
        private const val OVERVIEW_COOLDOWN_MS = 60_000L

        fun factory(
            repository: StatsRepository,
            settingsStore: SettingsStore,
            overviewRepository: ScopeOverviewRepository = NoOpScopeOverviewRepository
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                MainViewModel(
                    repository = repository,
                    settingsStore = settingsStore,
                    overviewRepository = overviewRepository
                )
            }
        }
    }
}
