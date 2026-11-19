package com.example.callcounter.domain

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** 周期起点计算：周从周一开始，月从当月 1 日开始。 */
object StatsPeriods {

    fun startOf(mode: StatsViewMode, today: LocalDate): LocalDate = when (mode) {
        StatsViewMode.DAY -> today
        StatsViewMode.WEEK -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        StatsViewMode.MONTH -> today.withDayOfMonth(1)
    }
}
