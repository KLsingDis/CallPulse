package com.example.callcounter.ui.main

import com.example.callcounter.data.model.CallStats
import com.example.callcounter.data.model.PeriodStats
import com.example.callcounter.data.model.ScopeOverview
import com.example.callcounter.data.model.ScopeOverviewMember
import com.example.callcounter.data.prefs.SettingsStore
import com.example.callcounter.data.prefs.UserSettings
import com.example.callcounter.data.repo.ScopeOverviewOutcome
import com.example.callcounter.data.repo.ScopeOverviewRepository
import com.example.callcounter.data.repo.ScopeOverviewSnapshot
import com.example.callcounter.data.repo.StatsRepository
import com.example.callcounter.domain.CallLogRules
import com.example.callcounter.domain.StatsViewMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
class MainViewModelOverviewTest {

    private val dispatcher = StandardTestDispatcher()
    private val zone = ZoneId.of("Asia/Shanghai")
    private val today = "2026-12-19"
    private val clock = Clock.fixed(
        LocalDate.of(2026, 12, 19).atTime(18, 6).atZone(zone).toInstant(),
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

    private fun overview(
        role: String = "operations",
        total: Int = 373,
        scopeKind: String = "store",
        noticeCode: String = "",
        fetchedAt: Long = 1_700_000_000_000L
    ) = ScopeOverview(
        date = today,
        role = role,
        roleLabel = if (role == "supervisor") "主管" else "店长",
        scopeKind = scopeKind,
        scopeLabel = if (role == "supervisor") "我的小组" else "人民路店",
        memberCount = 9,
        noticeCode = noticeCode,
        totalCallOutgoing = total,
        totalCallIncoming = 37,
        staffTotal = 9,
        reportedTotal = 7,
        missingTotal = 2,
        missingNames = listOf("吴桐", "孙悦"),
        members = listOf(
            ScopeOverviewMember(
                displayName = "王芳",
                isMe = false,
                callOutgoing = 86,
                callIncoming = 9,
                reported = true,
                updatedAt = "2026-12-19 18:05"
            )
        ),
        serverTime = "2026-12-19 18:06:12",
        fetchedAtMillis = fetchedAt
    )

    private fun success(ov: ScopeOverview): ScopeOverviewOutcome =
        ScopeOverviewOutcome(
            success = true,
            role = ov.role,
            roleLabel = ov.roleLabel,
            snapshot = ScopeOverviewSnapshot(
                overview = ov,
                fromCache = false,
                fetchedAtMillis = ov.fetchedAtMillis
            )
        )

    private fun failure(message: String = "网络错误", code: String = "NETWORK_ERROR"): ScopeOverviewOutcome =
        ScopeOverviewOutcome(success = false, message = message, code = code)

    @Test
    fun `store manager loads overview and exposes visible data`() = runTest(dispatcher) {
        val repo = FakeOverviewRepo(role = "operations", handler = { success(overview()) })
        val vm = newVm(repo)

        vm.refreshScopeOverview(force = true)
        advanceUntilIdle()

        val state = vm.state.value.scopeOverview
        assertTrue(state.visible)
        assertFalse(state.loading)
        assertFalse(state.stale)
        assertEquals(373, state.data?.totalCallOutgoing)
        assertEquals("人民路店", state.data?.scopeLabel)
        assertEquals(1, repo.fetchCount)
    }

    @Test
    fun `personal known role hides card without network request`() = runTest(dispatcher) {
        val repo = FakeOverviewRepo(role = "sales", handler = { success(overview(role = "sales")) })
        val vm = newVm(repo)

        vm.refreshScopeOverview(force = true)
        advanceUntilIdle()

        assertFalse(vm.state.value.scopeOverview.visible)
        assertEquals(0, repo.fetchCount)
    }

    @Test
    fun `old bound device with blank role fetches once to discover role`() = runTest(dispatcher) {
        val supervisor = overview(role = "supervisor", total = 255, scopeKind = "team")
        val repo = FakeOverviewRepo(role = "", handler = { success(supervisor) })
        val vm = newVm(repo)

        vm.refreshScopeOverview(force = true)
        advanceUntilIdle()

        val state = vm.state.value.scopeOverview
        assertTrue(state.visible)
        assertEquals(255, state.data?.totalCallOutgoing)
        assertEquals("supervisor", state.data?.role)
        assertEquals(1, repo.fetchCount)
    }

    @Test
    fun `cached overview stays visible and marked stale when refresh fails`() = runTest(dispatcher) {
        val cached = ScopeOverviewSnapshot(overview = overview(), fromCache = true, fetchedAtMillis = 1_700_000_000_000L)
        val repo = FakeOverviewRepo(role = "operations", cached = cached, handler = { failure() })
        val vm = newVm(repo)

        vm.refreshScopeOverview(force = true)
        advanceUntilIdle()

        val state = vm.state.value.scopeOverview
        assertTrue(state.visible)
        assertFalse(state.loading)
        assertTrue(state.stale)
        assertEquals(373, state.data?.totalCallOutgoing)
        assertEquals("", state.error)
    }

    @Test
    fun `failure without cache exposes error state`() = runTest(dispatcher) {
        val repo = FakeOverviewRepo(role = "operations", cached = null, handler = {
            failure("设备绑定已失效，请重新绑定", "DEVICE_TOKEN_INVALID")
        })
        val vm = newVm(repo)

        vm.refreshScopeOverview(force = true)
        advanceUntilIdle()

        val state = vm.state.value.scopeOverview
        assertTrue(state.visible)
        assertFalse(state.loading)
        assertFalse(state.stale)
        assertEquals(null, state.data)
        assertEquals("设备绑定已失效，请重新绑定", state.error)
        assertEquals("DEVICE_TOKEN_INVALID", state.errorCode)
    }

    @Test
    fun `resume refresh is throttled by sixty second cooldown unless forced`() = runTest(dispatcher) {
        val snapshot = ScopeOverviewSnapshot(overview = overview(), fromCache = false, fetchedAtMillis = 1_700_000_000_000L)
        val repo = FakeOverviewRepo(role = "operations", cached = snapshot, handler = { success(overview()) })
        val vm = newVm(repo)

        vm.refreshScopeOverview(force = false)
        advanceUntilIdle()
        assertEquals(1, repo.fetchCount)

        vm.refreshScopeOverview(force = false)
        advanceUntilIdle()
        assertEquals(1, repo.fetchCount)

        vm.refreshScopeOverview(force = true)
        advanceUntilIdle()
        assertEquals(2, repo.fetchCount)
    }

    @Test
    fun `rebind clearing cache drops old memory and fetches new account`() = runTest(dispatcher) {
        val repo = FakeOverviewRepo(role = "operations", cached = null, handler = { success(overview(total = 373)) })
        val vm = newVm(repo)

        vm.refreshScopeOverview(force = true)
        advanceUntilIdle()
        assertEquals(373, vm.state.value.scopeOverview.data?.totalCallOutgoing)

        // 模拟换绑：磁盘缓存已清空，新账号角色相同但数据不同；同毫秒 onResume 不能被冷却挡住或展示旧数据。
        repo.handler = { success(overview(total = 10)) }
        vm.refreshScopeOverview(force = false)
        advanceUntilIdle()
        assertEquals(2, repo.fetchCount)
        assertEquals(10, vm.state.value.scopeOverview.data?.totalCallOutgoing)
    }

    @Test
    fun `unbound device clears overview state`() = runTest(dispatcher) {
        val repo = FakeOverviewRepo(bound = false, role = "operations", handler = { success(overview()) })
        val vm = newVm(repo)

        vm.refreshScopeOverview(force = true)
        advanceUntilIdle()

        assertFalse(vm.state.value.scopeOverview.visible)
        assertEquals(0, repo.fetchCount)
    }

    private fun newVm(repo: FakeOverviewRepo): MainViewModel = MainViewModel(
        repository = FakeStatsRepository(),
        settingsStore = FakeSettingsStore(),
        clock = clock,
        overviewRepository = repo
    )

    private class FakeStatsRepository : StatsRepository {
        override suspend fun loadReport(mode: StatsViewMode, rules: CallLogRules): PeriodStats =
            PeriodStats(summary = CallStats(), daily = emptyList())
    }

    private class FakeSettingsStore : SettingsStore {
        override var settings: UserSettings = UserSettings()
        override var callLogPermissionAsked: Boolean = false
        override var notificationPermissionAsked: Boolean = false
        override var remindedToday: Boolean = false
        override var lastDate: String = "2026-12-19"
        override var reportWindow: Pair<Int, Int>? = null

        override fun resetDaily(date: String) {
            remindedToday = false
            lastDate = date
        }
    }

    private class FakeOverviewRepo(
        var bound: Boolean = true,
        var role: String = "operations",
        var cached: ScopeOverviewSnapshot? = null,
        var handler: suspend (String) -> ScopeOverviewOutcome
    ) : ScopeOverviewRepository {
        var fetchCount = 0

        override fun isBound(): Boolean = bound
        override fun boundRole(): String = role
        override fun loadCached(today: String): ScopeOverviewSnapshot? = cached

        override suspend fun fetch(today: String): ScopeOverviewOutcome {
            fetchCount += 1
            return handler(today)
        }
    }
}
