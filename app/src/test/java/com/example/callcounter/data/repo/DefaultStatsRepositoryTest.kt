package com.example.callcounter.data.repo

import com.example.callcounter.data.model.CallLogItem
import com.example.callcounter.data.model.CallStats
import com.example.callcounter.data.source.CallLogSource
import com.example.callcounter.domain.CallLogRules
import com.example.callcounter.domain.CallTypes
import com.example.callcounter.domain.StatsViewMode
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultStatsRepositoryTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val clock = Clock.fixed(
        LocalDate.of(2026, 11, 19).atTime(10, 0).atZone(zone).toInstant(),
        zone
    )
    private val rules = CallLogRules(dedupMinutes = 5, filterShortNumbers = true)
    private val labelFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

    @Test
    fun `day report queries from today midnight and has no daily breakdown`() = runTest {
        val source = RecordingSource()
        val repo = repository(source, UnconfinedTestDispatcher(testScheduler))
        source.calls = listOf(call("13800000001", CallTypes.INCOMING, LocalDate.of(2026, 11, 19)))

        val report = repo.loadReport(StatsViewMode.DAY, rules)

        assertEquals(midnightOf(LocalDate.of(2026, 11, 19)), source.lastStartMillis)
        assertEquals(CallStats(incoming = 1), report.summary)
        assertEquals(emptyList<Any>(), report.daily)
        assertNull(report.daily.firstOrNull())
    }

    @Test
    fun `week report starts monday and fills daily rows`() = runTest {
        val source = RecordingSource()
        val repo = repository(source, UnconfinedTestDispatcher(testScheduler))
        source.calls = listOf(
            call("13800000001", CallTypes.INCOMING, LocalDate.of(2026, 11, 16)),
            call("13800000002", CallTypes.OUTGOING, LocalDate.of(2026, 11, 19))
        )

        val report = repo.loadReport(StatsViewMode.WEEK, rules)

        assertEquals(midnightOf(LocalDate.of(2026, 11, 16)), source.lastStartMillis)
        assertEquals(listOf("2026-11-16", "2026-11-17", "2026-11-18", "2026-11-19"), report.daily.map { it.date })
        assertEquals(listOf(1, 0, 0, 1), report.daily.map { it.total })
        assertEquals(2, report.summary.total)
    }

    @Test
    fun `month report starts on the first day`() = runTest {
        val source = RecordingSource()
        val repo = repository(source, UnconfinedTestDispatcher(testScheduler))

        repo.loadReport(StatsViewMode.MONTH, rules)

        assertEquals(midnightOf(LocalDate.of(2026, 11, 1)), source.lastStartMillis)
    }

    @Test
    fun `rules are applied before aggregation`() = runTest {
        val source = RecordingSource()
        val repo = repository(source, UnconfinedTestDispatcher(testScheduler))
        source.calls = listOf(
            call("123456", CallTypes.OUTGOING, LocalDate.of(2026, 11, 19)),
            call("13800000001", CallTypes.OUTGOING, LocalDate.of(2026, 11, 19)),
            call("13800000001", CallTypes.OUTGOING, LocalDate.of(2026, 11, 19), extraMinutes = 2)
        )

        val report = repo.loadReport(StatsViewMode.DAY, rules)

        assertEquals(CallStats(outgoing = 1), report.summary)
    }

    private fun repository(source: CallLogSource, dispatcher: CoroutineDispatcher) =
        DefaultStatsRepository(
            source = source,
            clock = clock,
            ioDispatcher = dispatcher,
            dayLabelFormatter = labelFormatter
        )

    private fun midnightOf(date: LocalDate): Long =
        date.atStartOfDay(zone).toInstant().toEpochMilli()

    private fun call(
        number: String,
        type: Int,
        date: LocalDate,
        extraMinutes: Long = 0
    ) = CallLogItem(
        number = number,
        type = type,
        date = date.atTime(10, 0).atZone(zone).toInstant().toEpochMilli() + extraMinutes * 60_000L,
        duration = 20
    )

    private class RecordingSource : CallLogSource {
        var lastStartMillis: Long? = null
        var calls: List<CallLogItem> = emptyList()

        override fun loadSince(startMillis: Long): List<CallLogItem> {
            lastStartMillis = startMillis
            return calls
        }
    }
}
