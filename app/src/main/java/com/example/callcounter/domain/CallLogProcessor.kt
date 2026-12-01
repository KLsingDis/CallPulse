package com.example.callcounter.domain

import com.example.callcounter.data.model.CallDayStats
import com.example.callcounter.data.model.CallLogItem
import com.example.callcounter.data.model.CallStats
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 纯函数统计核心：输入通话记录，输出统计结果。
 *
 * 这里不依赖 Android API，也不读写任何存储，便于用 JVM 单元测试锁定口径。
 * 处理顺序固定为「类型/短号过滤 → 按时间排序 → 窗口去重 → 时段裁剪 → 汇总」。
 *
 * 时段裁剪为什么放在去重**之后**（2026-11-30）：去重窗口（默认 5 分钟）可能跨过
 * 下班时间点。若先按时段裁掉窗口末尾那通，去重结果会与全天口径不一致——
 * 同一通电话在「全天」里被合并、在「工作时段」里却成了独立一通。
 * 先去重再裁剪，两种口径的计数关系才单调可解释。
 */
object CallLogProcessor {

    fun filterAndDedup(items: List<CallLogItem>, rules: CallLogRules): List<CallLogItem> {
        val threshold = rules.shortNumberThreshold.coerceAtLeast(0)
        val accepted = items
            .filter { item ->
                if (item.type != CallTypes.INCOMING && item.type != CallTypes.OUTGOING) {
                    return@filter false
                }
                if (rules.filterShortNumbers && item.digits().length < threshold) {
                    return@filter false
                }
                true
            }
            .sortedBy { it.date }

        val windowMillis = rules.dedupMinutes.coerceAtLeast(0) * 60_000L
        val lastSeen = HashMap<String, Long>(accepted.size)
        val deduped = accepted.filter { item ->
            val key = "${item.type}_${item.number}"
            val previous = lastSeen[key]
            if (previous == null || item.date - previous > windowMillis) {
                lastSeen[key] = item.date
                true
            } else {
                false
            }
        }
        return applyTimeWindow(deduped, rules)
    }

    /** 按时段裁剪；未设时段时原样返回（全天口径）。 */
    fun applyTimeWindow(items: List<CallLogItem>, rules: CallLogRules): List<CallLogItem> {
        val start = rules.windowStartMinuteOfDay
        val end = rules.windowEndMinuteOfDay
        if (start == null || end == null) return items
        return items.filter { item ->
            val minute = minuteOfDay(item.date)
            minute >= start && minute <= end
        }
    }

    /**
     * 取通话时刻在当天的分钟数。
     *
     * 用系统默认时区而不是写死 UTC+8：跨时区部署时「9:30–18:30」应按当地
     * 墙上时间算。Calendar.getInstance() 读的就是系统时区。
     */
    private fun minuteOfDay(epochMillis: Long): Int {
        val calendar = java.util.Calendar.getInstance()
        calendar.timeInMillis = epochMillis
        return calendar.get(java.util.Calendar.HOUR_OF_DAY) * 60 +
            calendar.get(java.util.Calendar.MINUTE)
    }

    fun summarize(items: List<CallLogItem>): CallStats = CallStats(
        incoming = items.count { it.type == CallTypes.INCOMING },
        outgoing = items.count { it.type == CallTypes.OUTGOING }
    )

    /**
     * 按本地日期分组，并补齐 [start] 至 [end]（含端点）之间没有通话的日期。
     */
    fun buildDaily(
        items: List<CallLogItem>,
        start: LocalDate,
        end: LocalDate,
        zoneId: ZoneId,
        label: (LocalDate) -> String
    ): List<CallDayStats> {
        val grouped = items.groupBy { item ->
            Instant.ofEpochMilli(item.date).atZone(zoneId).toLocalDate()
        }
        val result = ArrayList<CallDayStats>()
        var day = start
        while (!day.isAfter(end)) {
            val calls = grouped[day].orEmpty()
            result += CallDayStats(
                date = label(day),
                incoming = calls.count { it.type == CallTypes.INCOMING },
                outgoing = calls.count { it.type == CallTypes.OUTGOING }
            )
            day = day.plusDays(1)
        }
        return result
    }

    private fun CallLogItem.digits(): String = number.replace(NON_DIGIT, "")

    private val NON_DIGIT = Regex("[^0-9]")
}
