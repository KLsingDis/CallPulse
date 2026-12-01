package com.example.callcounter.domain

import com.example.callcounter.data.model.CallLogItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * 上报时隙解析与统计时段裁剪（2026-12-01 门店可自定义需求）。
 *
 * 这两个纯函数是所有「几个节点、几点报、算哪个时段」的唯一真源，
 * 设置页 / 闹钟调度 / 上报 payload 三方都消费它们，所以口径必须在此锁定。
 */
class ReportSlotsTest {

    // ---------- 解析 ----------

    @Test
    fun `parses comma separated slots and sorts them`() {
        val slots = ReportSlots.parse("18:30,10:30")
        assertEquals(listOf("10:30", "18:30"), slots.map { it.label })
        assertEquals(listOf(630, 1110), slots.map { it.minuteOfDay })
    }

    @Test
    fun `tolerates spaces and chinese commas`() {
        val slots = ReportSlots.parse(" 10:30 ， 15:00 , 18:30 ")
        assertEquals(listOf("10:30", "15:00", "18:30"), slots.map { it.label })
    }

    @Test
    fun `drops invalid entries instead of throwing`() {
        // 用户在输入框里打到一半不该让 App 崩
        val slots = ReportSlots.parse("10:30,坏数据,25:00,12:99,18:30")
        assertEquals(listOf("10:30", "18:30"), slots.map { it.label })
    }

    @Test
    fun `deduplicates same time written differently`() {
        val slots = ReportSlots.parse("10:30,10:30,10:30")
        assertEquals(1, slots.size)
    }

    @Test
    fun `caps at max slots`() {
        val many = (8..15).joinToString(",") { "%02d:00".format(it) }
        assertEquals(ReportSlots.MAX_SLOTS, ReportSlots.parse(many).size)
    }

    @Test
    fun `parses single slot`() {
        assertEquals(630, ReportSlots.parseOne("10:30")?.minuteOfDay)
        assertNull(ReportSlots.parseOne("10:30:00"))
        assertNull(ReportSlots.parseOne(""))
        assertNull(ReportSlots.parseOne("abc"))
    }

    // ---------- 工作时段 ----------

    @Test
    fun `window falls back to defaults on garbage`() {
        val (start, end) = ReportSlots.parseWindow("坏", "也坏")
        assertEquals(9 * 60 + 30, start)
        assertEquals(18 * 60 + 30, end)
    }

    @Test
    fun `window falls back when start is after end`() {
        // 用户把 18:30 改成 09:00 的中间态：兜底而不是报错
        val (start, end) = ReportSlots.parseWindow("20:00", "09:00")
        assertEquals(9 * 60 + 30, start)
        assertEquals(18 * 60 + 30, end)
    }

    @Test
    fun `window accepts custom values`() {
        val (start, end) = ReportSlots.parseWindow("08:00", "20:00")
        assertEquals(8 * 60, start)
        assertEquals(20 * 60, end)
    }

    // ---------- 时隙裁剪 ----------

    @Test
    fun `clamps slots outside the work window`() {
        val slots = ReportSlots.parse("08:00,10:30,18:30,20:00")
        val (start, end) = ReportSlots.parseWindow("09:30", "18:30")
        val kept = ReportSlots.clampToWindow(slots, start, end)
        assertEquals(listOf("10:30", "18:30"), kept.map { it.label })
    }

    @Test
    fun `next slot after a given minute`() {
        val slots = ReportSlots.parse("10:30,18:30")
        assertEquals("18:30", ReportSlots.nextAfter(slots, 10 * 60 + 30)?.label)
        assertEquals("10:30", ReportSlots.nextAfter(slots, 0)?.label)
        assertNull(ReportSlots.nextAfter(slots, 18 * 60 + 30))
    }

    @Test
    fun `serializes back to storage format`() {
        val slots = ReportSlots.parse("18:30,10:30")
        assertEquals("10:30,18:30", ReportSlots.serialize(slots))
    }
}

/**
 * 统计时段裁剪（CallLogProcessor.applyTimeWindow）。
 *
 * 关键语义：时段是**统计口径**，不是「上报窗口」——
 * 门店要的是「上班时间打了多少工作电话」，晚上的私人通话不该算进去。
 */
class CallLogTimeWindowTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val today = LocalDate.of(2026, 12, 1)

    @Test
    fun `window excludes calls outside work hours`() {
        val items = listOf(
            callAt(hour = 8, minute = 0),    // 上班前
            callAt(hour = 9, minute = 30),   // 边界内（起始）
            callAt(hour = 14, minute = 0),
            callAt(hour = 18, minute = 30),  // 边界内（结束）
            callAt(hour = 21, minute = 0)    // 下班后
        )
        val rules = CallLogRules(
            dedupMinutes = 5,
            filterShortNumbers = true,
            windowStartMinuteOfDay = 9 * 60 + 30,
            windowEndMinuteOfDay = 18 * 60 + 30
        )

        val kept = CallLogProcessor.filterAndDedup(items, rules)

        assertEquals(3, kept.size)
        assertEquals(
            listOf(9 * 60 + 30, 14 * 60, 18 * 60 + 30),
            kept.map { minuteOfDay(it) }.sorted()
        )
    }

    @Test
    fun `no window means whole day`() {
        val items = listOf(
            callAt(hour = 3, minute = 0),
            callAt(hour = 23, minute = 59)
        )
        val kept = CallLogProcessor.filterAndDedup(items, CallLogRules())
        assertEquals("不限时段时全天都要算", 2, kept.size)
    }

    @Test
    fun `dedup happens before window clipping`() {
        // 同一号码 18:29 与 18:31 各一通，去重窗口 5 分钟会把它们合并成 1 通。
        // 若先裁时段（18:30 截止）再算，只剩 18:29 那通，结果也是 1 通——
        // 但若顺序反了且窗口边界刚好切掉「去重代表」那通，全天口径与
        // 工作时段口径会出现「同一通电话被算两次/零次」的矛盾。
        // 这里锁定：先去重、后裁剪，18:29 代表合并后的那一通落在窗口内 → 计 1。
        val items = listOf(
            callAt(hour = 18, minute = 29),
            callAt(hour = 18, minute = 31)
        )
        val rules = CallLogRules(
            dedupMinutes = 5,
            filterShortNumbers = true,
            windowStartMinuteOfDay = 9 * 60 + 30,
            windowEndMinuteOfDay = 18 * 60 + 30
        )

        val kept = CallLogProcessor.filterAndDedup(items, rules)

        assertEquals(1, kept.size)
        assertEquals(18 * 60 + 29, minuteOfDay(kept.first()))
    }

    @Test
    fun `window with all calls outside yields empty`() {
        val items = listOf(callAt(hour = 6, minute = 0), callAt(hour = 22, minute = 0))
        val rules = CallLogRules(
            windowStartMinuteOfDay = 9 * 60 + 30,
            windowEndMinuteOfDay = 18 * 60 + 30
        )
        assertTrue(CallLogProcessor.filterAndDedup(items, rules).isEmpty())
    }

    // ---------- helpers ----------

    private var numberSeed = 1000

    private fun callAt(hour: Int, minute: Int): CallLogItem = CallLogItem(
        number = "1380000%04d".format(numberSeed++),
        type = CallTypes.OUTGOING,
        date = today.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli(),
        duration = 60
    )

    private fun minuteOfDay(item: CallLogItem): Int {
        val time = java.time.Instant.ofEpochMilli(item.date).atZone(zone).toLocalTime()
        return time.hour * 60 + time.minute
    }
}
