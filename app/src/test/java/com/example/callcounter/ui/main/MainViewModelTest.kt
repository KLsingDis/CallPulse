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
import kotlinx.coroutines.async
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
    fun `refresh exposes today summary and progress`() = runTest(dispatcher) {
        val vm = MainViewModel(FakeStatsRepository(report(total = 25)), FakeSettingsStore(), clock)

        vm.refresh()
        advanceUntilIdle()

        val state = vm.state.value
        assertEquals(StatsViewMode.DAY, state.mode)
        assertEquals(25, state.summary.total)
        assertEquals(50, state.settings.targetCount)
        assertEquals(50, state.progressPercent)
        assertEquals("2026-11-19", state.updatedDate)
        assertFalse(state.loading)
    }

    @Test
    fun `progress is capped at 100 in day mode and hidden in week mode`() = runTest(dispatcher) {
        val repository = FakeStatsRepository(report(total = 80, outgoing = 120))
        val vm = MainViewModel(repository, FakeSettingsStore(), clock)

        vm.refresh()
        advanceUntilIdle()
        assertEquals(100, vm.state.value.progressPercent)

        vm.selectMode(StatsViewMode.WEEK)
        advanceUntilIdle()
        assertEquals(0, vm.state.value.progressPercent)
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
    }

    @Test
    fun `saveTarget persists and updates progress immediately`() = runTest(dispatcher) {
        val repository = FakeStatsRepository(report(total = 30))
        val store = FakeSettingsStore()
        val vm = MainViewModel(repository, store, clock)

        vm.refresh()
        advanceUntilIdle()
        vm.saveTarget(" 40 ")

        assertEquals(40, store.settings.targetCount)
        assertEquals(40, vm.state.value.settings.targetCount)
        assertEquals(75, vm.state.value.progressPercent)

        vm.saveTarget("oops")
        assertEquals(UserSettings.DEFAULT_TARGET, store.settings.targetCount)
    }

    @Test
    fun `target reached emits event once per day`() = runTest(dispatcher) {
        val store = FakeSettingsStore()
        val vm = MainViewModel(FakeStatsRepository(report(total = 60)), store, clock)
        val event = async { vm.events.first() }

        vm.refresh()
        advanceUntilIdle()

        assertEquals(MainUiEvent.TargetReached(60), event.await())
        assertTrue(store.remindedToday)

        vm.refresh()
        advanceUntilIdle()
        assertTrue(store.remindedToday)
    }

    @Test
    fun `init resets daily reminder flag when date changes`() = runTest(dispatcher) {
        val store = FakeSettingsStore().apply {
            remindedToday = true
            lastDate = "2026-11-18"
        }
        MainViewModel(FakeStatsRepository(report(total = 0)), store, clock)

        assertFalse(store.remindedToday)
        assertEquals("2026-11-19", store.lastDate)
    }

    @Test
    fun `rules passed to repository follow stored settings`() = runTest(dispatcher) {
        val repository = FakeStatsRepository(report(total = 0))
        val store = FakeSettingsStore(UserSettings(dedupMinutes = 12, filterShortNumbers = false))
        val vm = MainViewModel(repository, store, clock)

        vm.refresh()
        advanceUntilIdle()

        assertEquals(CallLogRules(dedupMinutes = 12, filterShortNumbers = false), repository.lastRules)
    }

    private fun report(
        total: Int,
        outgoing: Int = total,
        daily: List<CallDayStats> = emptyList()
    ) = PeriodStats(
        summary = CallStats(incoming = total - outgoing, outgoing = outgoing),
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
        override var callLogPermissionAsked: Boolean = false
        override var notificationPermissionAsked: Boolean = false
        override var remindedToday: Boolean = false
        override var lastDate: String = ""
        override var reportWindow: Pair<Int, Int>? = null

        override fun resetDaily(date: String) {
            remindedToday = false
            lastDate = date
        }
    }
}
