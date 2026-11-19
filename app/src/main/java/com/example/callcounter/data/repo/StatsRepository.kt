package com.example.callcounter.data.repo

import com.example.callcounter.data.model.PeriodStats
import com.example.callcounter.data.source.CallLogSource
import com.example.callcounter.domain.CallLogProcessor
import com.example.callcounter.domain.CallLogRules
import com.example.callcounter.domain.StatsPeriods
import com.example.callcounter.domain.StatsViewMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

interface StatsRepository {
    suspend fun loadReport(mode: StatsViewMode, rules: CallLogRules): PeriodStats
}

/**
 * 聚合一次统计请求：按周期起点查询 → 过滤去重 → 汇总/按天明细。
 *
 * IO 线程与时钟均可注入，因此不需要真机即可验证边界行为。
 */
class DefaultStatsRepository(
    private val source: CallLogSource,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val dayLabelFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MM-dd  E", Locale.getDefault())
) : StatsRepository {

    override suspend fun loadReport(mode: StatsViewMode, rules: CallLogRules): PeriodStats =
        withContext(ioDispatcher) {
            val zone = clock.zone
            val today = LocalDate.now(clock)
            val start = StatsPeriods.startOf(mode, today)
            val startMillis = start.atStartOfDay(zone).toInstant().toEpochMilli()

            val calls = CallLogProcessor.filterAndDedup(loadCalls(startMillis), rules)
            val daily = if (mode == StatsViewMode.DAY) {
                emptyList()
            } else {
                CallLogProcessor.buildDaily(
                    items = calls,
                    start = start,
                    end = today,
                    zoneId = zone,
                    label = { dayLabelFormatter.format(it) }
                )
            }
            PeriodStats(
                summary = CallLogProcessor.summarize(calls),
                daily = daily
            )
        }

    private fun loadCalls(startMillis: Long) = try {
        source.loadSince(startMillis)
    } catch (error: SecurityException) {
        // 运行中权限被撤销时，交给上层按「无权限」处理，不能把异常抛到主线程。
        throw error
    }
}
