package com.example.callcounter.domain

object TodayOnlyPolicy {

    fun isUploadable(date: String, today: String): Boolean = date == today

    /**
     * 返回当前时刻已经到点、但今天还没有成功记录的最后一个节点。
     * 用于 App 回到前台时的当日自愈补报，不会补历史日期。
     */
    fun latestMissingSlot(
        slots: List<ReportSlots.Slot>,
        nowMinuteOfDay: Int,
        doneSlotsToday: Set<String>
    ): String? = slots
        .filter { it.minuteOfDay <= nowMinuteOfDay }
        .lastOrNull { it.label !in doneSlotsToday }
        ?.label
}
