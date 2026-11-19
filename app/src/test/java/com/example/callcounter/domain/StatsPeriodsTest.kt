package com.example.callcounter.domain

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class StatsPeriodsTest {

    @Test
    fun `week starts on monday`() {
        val cases = mapOf(
            LocalDate.of(2026, 11, 16) to LocalDate.of(2026, 11, 16), // 周一
            LocalDate.of(2026, 11, 19) to LocalDate.of(2026, 11, 16), // 周四
            LocalDate.of(2026, 11, 22) to LocalDate.of(2026, 11, 16), // 周日
            LocalDate.of(2026, 11, 23) to LocalDate.of(2026, 11, 23)  // 下周一
        )

        cases.forEach { (today, expected) ->
            assertEquals(expected, StatsPeriods.startOf(StatsViewMode.WEEK, today))
        }
    }

    @Test
    fun `month starts on the first day`() {
        assertEquals(
            LocalDate.of(2026, 11, 1),
            StatsPeriods.startOf(StatsViewMode.MONTH, LocalDate.of(2026, 11, 19))
        )
    }

    @Test
    fun `day starts at today`() {
        val today = LocalDate.of(2026, 11, 19)
        assertEquals(today, StatsPeriods.startOf(StatsViewMode.DAY, today))
    }
}
