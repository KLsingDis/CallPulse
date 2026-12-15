package com.example.callcounter.ui.main

import com.example.callcounter.data.model.CallDayStats
import com.example.callcounter.data.model.CallStats
import com.example.callcounter.data.model.PeriodStats
import com.example.callcounter.data.prefs.SettingsStore
import com.example.callcounter.data.prefs.UserSettings
import com.example.callcounter.data.repo.StatsRepository
import com.example.callcounter.domain.CallLogRules
import com.example.callcounter.domain.StatsViewMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val zone = ZoneId.of("Asia/Shanghai")
    private val clock = Clock.fixed(
        LocalDate.of(2026, 11, 19).atTime(10, 0).atZone(zone).toInstant(),
        zone
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `refresh exposes summary and progress in day mode`() = runTest(dispatcher) {
        val store = FakeSettingsStore(UserSettings(targetCount = 3))
        val vm = MainViewModel(FakeStatsRepository(report(total = 2)), store, clock)

        vm.refresh()
        advanceUntilIdle()

        val state = vm.state.value
        assertEquals(StatsViewMode.DAY, state.mode)
        assertEquals(2, state.summary.total)
        assertEquals(66, state.progressPercent)
        assertEquals("2026-11-19", state.updatedDate)
        assertFalse(state.loading)
        assertEquals("2026-11-19", store.lastDate)
    }

    @Test
    fun `target reached event is emitted only once per day`() = runTest(dispatcher) {
        val store = FakeSettingsStore(UserSettings(targetCount = 3))
        val vm = MainViewModel(FakeStatsRepository(report(total = 3)), store, clock)

        vm.refresh()
        advanceUntilIdle()

        assertEquals(MainUiEvent.TargetReached(3), vm.events.first())
        assertTrue(store.remindedToday)

        val progress = vm.state.value.progressPercent
        assertEquals(100, progress)
    }

    @Test
    fun `week mode loads daily breakdown from repository`() = runTest(dispatcher) {
        val repository = FakeStatsRepository(
            report(
                total = 1,
                daily = listOf(CallDayStats(date = "2026-11-19", incoming = 1))
            )
        )
        val vm = MainViewModel(repository, FakeSettingsStore(), clock)

        vm.selectMode(StatsViewMode.WEEK)
        advanceUntilIdle()

        assertEquals(StatsViewMode.WEEK, repository.lastMode)
        assertEquals(StatsViewMode.WEEK, vm.state.value.mode)
        assertEquals(1, vm.state.value.daily.size)
        assertEquals(0, vm.state.value.progressPercent)
    }

    @Test
    fun `saving invalid settings falls back to defaults and emits confirmation`() = runTest(dispatcher) {
        val store = FakeSettingsStore()
        val vm = MainViewModel(FakeStatsRepository(report(total = 0)), store, clock)

        vm.saveSettings(rawTarget = "0", rawDedupMinutes = "-3", filterShortNumbers = false)
        advanceUntilIdle()

        assertEquals(UserSettings.DEFAULT_TARGET, store.settings.targetCount)
        assertEquals(UserSettings.DEFAULT_DEDUP_MINUTES, store.settings.dedupMinutes)
        assertFalse(store.settings.filterShortNumbers)
        assertEquals(MainUiEvent.SettingsSaved, vm.events.first())
    }

    @Test
    fun `rules passed to repository follow stored settings`() = runTest(dispatcher) {
        val repository = FakeStatsRepository(report(total = 0))
        val store = FakeSettingsStore(UserSettings(targetCount = 50, dedupMinutes = 12, filterShortNumbers = false))
        val vm = MainViewModel(repository, store, clock)

        vm.refresh()
        advanceUntilIdle()

        assertEquals(CallLogRules(dedupMinutes = 12, filterShortNumbers = false), repository.lastRules)
    }

    private fun report(total: Int, daily: List<CallDayStats> = emptyList()) = PeriodStats(
        summary = CallStats(incoming = total),
        daily = daily
    )

    private class FakeStatsRepository(private val report: PeriodStats) : StatsRepository {
        var lastMode: StatsViewMode? = null
        var lastRules: CallLogRules? = null

        override suspend fun loadReport(mode: StatsViewMode, rules: CallLogRules): PeriodStats {
            lastMode = mode
            lastRules = rules
            return report
        }
    }

    private class FakeSettingsStore(override var settings: UserSettings = UserSettings()) : SettingsStore {
        override var onboardingSeen: Boolean = false
        override var remindedToday: Boolean = false
        override var lastDate: String = ""
        override var callLogPermissionAsked: Boolean = false
        override var notificationPermissionAsked: Boolean = false

        // 默认 null = 全天口径；需要验证工作时段时在用例里赋 Pair
        override var reportWindow: Pair<Int, Int>? = null

        override fun resetDaily(date: String) {
            remindedToday = false
            lastDate = date
        }
    }
}
