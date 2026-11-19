package com.example.callcounter.domain

import com.example.callcounter.data.model.CallLogItem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CallLogProcessorTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val rules = CallLogRules(dedupMinutes = 5, filterShortNumbers = true)

    @Test
    fun `only incoming and outgoing calls are counted`() {
        val items = listOf(
            call(number = "13800000001", type = CallTypes.INCOMING, minutes = 0),
            call(number = "13800000002", type = CallTypes.OUTGOING, minutes = 1),
            call(number = "13800000003", type = MISSED, minutes = 2)
        )

        val accepted = CallLogProcessor.filterAndDedup(items, rules)

        assertEquals(listOf(CallTypes.INCOMING, CallTypes.OUTGOING), accepted.map { it.type })
        assertEquals(2, CallLogProcessor.summarize(accepted).total)
    }

    @Test
    fun `short numbers are excluded when filtering is on`() {
        val items = listOf(
            call(number = "123456", type = CallTypes.OUTGOING, minutes = 0),
            call(number = "1234567", type = CallTypes.OUTGOING, minutes = 1),
            call(number = "123-4567", type = CallTypes.INCOMING, minutes = 2)
        )

        val accepted = CallLogProcessor.filterAndDedup(items, rules)

        assertEquals(2, accepted.size)
        assertTrue(accepted.none { it.number == "123456" })
    }

    @Test
    fun `short numbers are kept when filtering is off`() {
        val items = listOf(call(number = "110", type = CallTypes.OUTGOING, minutes = 0))

        val accepted = CallLogProcessor.filterAndDedup(
            items,
            rules.copy(filterShortNumbers = false)
        )

        assertEquals(1, accepted.size)
    }

    @Test
    fun `duplicates inside the window are dropped and outside the window are kept`() {
        val items = listOf(
            call(number = "13800000001", type = CallTypes.OUTGOING, minutes = 0),
            call(number = "13800000001", type = CallTypes.OUTGOING, minutes = 4),
            call(number = "13800000001", type = CallTypes.OUTGOING, minutes = 6),
            call(number = "13800000001", type = CallTypes.OUTGOING, minutes = 15)
        )

        val accepted = CallLogProcessor.filterAndDedup(items, rules)

        assertEquals(listOf(0L, 6L, 15L), accepted.map { minuteOffset(it) })
    }

    @Test
    fun `dedup key contains the call type`() {
        val items = listOf(
            call(number = "13800000001", type = CallTypes.INCOMING, minutes = 0),
            call(number = "13800000001", type = CallTypes.OUTGOING, minutes = 1)
        )

        val accepted = CallLogProcessor.filterAndDedup(items, rules)

        assertEquals(2, accepted.size)
    }

    @Test
    fun `dedup window of zero still removes identical timestamps`() {
        val items = listOf(
            call(number = "13800000001", type = CallTypes.OUTGOING, minutes = 0),
            call(number = "13800000001", type = CallTypes.OUTGOING, minutes = 0),
            call(number = "13800000001", type = CallTypes.OUTGOING, minutes = 1)
        )

        val accepted = CallLogProcessor.filterAndDedup(items, rules.copy(dedupMinutes = 0))

        assertEquals(2, accepted.size)
    }

    @Test
    fun `daily breakdown fills days without calls`() {
        val items = listOf(
            call(number = "13800000001", type = CallTypes.INCOMING, minutes = 0),
            call(number = "13800000002", type = CallTypes.OUTGOING, minutes = 0)
        )

        val daily = CallLogProcessor.buildDaily(
            items = items,
            start = LocalDate.of(2026, 11, 16),
            end = LocalDate.of(2026, 11, 19),
            zoneId = zone,
            label = { it.toString() }
        )

        assertEquals(listOf("2026-11-16", "2026-11-17", "2026-11-18", "2026-11-19"), daily.map { it.date })
        assertEquals(listOf(0, 0, 0, 2), daily.map { it.total })
    }

    @Test
    fun `calls are grouped by local date not UTC date`() {
        // 2026-11-16 00:30 +08:00 在 UTC 仍是 11-15。
        val item = CallLogItem(
            number = "13800000001",
            type = CallTypes.OUTGOING,
            date = LocalDate.of(2026, 11, 16)
                .atTime(0, 30)
                .atZone(zone)
                .toInstant()
                .toEpochMilli(),
            duration = 0
        )

        val daily = CallLogProcessor.buildDaily(
            items = listOf(item),
            start = LocalDate.of(2026, 11, 16),
            end = LocalDate.of(2026, 11, 17),
            zoneId = zone,
            label = { it.toString() }
        )

        assertEquals(1, daily.first().total)
        assertEquals(0, daily.last().total)
    }

    private fun call(number: String, type: Int, minutes: Long): CallLogItem = CallLogItem(
        number = number,
        type = type,
        date = LocalDate.of(2026, 11, 19)
            .atTime(10, 0)
            .atZone(zone)
            .toInstant()
            .toEpochMilli() + minutes * 60_000L,
        duration = 30
    )

    private fun minuteOffset(item: CallLogItem): Long {
        val base = LocalDate.of(2026, 11, 19).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        return (item.date - base) / 60_000L
    }

    private companion object {
        const val MISSED = 3
    }
}
