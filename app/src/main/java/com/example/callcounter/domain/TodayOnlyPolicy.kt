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

    /**
     * 手动重新上报应携带的时隙。
     *
     * 服务端只接受配置内的 slots，空 slot 会被 400 SLOT_INVALID 拒绝。
     * 优先使用当前时刻之前最后一个已到点节点（覆盖最新快照）；若尚未到任何节点，
     * 沿用第一个节点，但调用方不应据此把未到点的节点记为今日已完成。
     */
    fun slotForManualReport(
        slots: List<ReportSlots.Slot>,
        nowMinuteOfDay: Int
    ): ReportSlots.Slot? =
        slots.lastOrNull { it.minuteOfDay <= nowMinuteOfDay } ?: slots.firstOrNull()
}
