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
    ): String? {
        // 只补“当前最新已到点节点”。若 15:00 已完成，就不必回头再报 11:00：
        // 各 slot 都是当日累计值，较晚完成的节点已经覆盖了更早的快照，回头重报
        // 只会产生字段间倒挂（11:00 的累计反而大于 15:00）。
        val latestElapsed = slots.lastOrNull { it.minuteOfDay <= nowMinuteOfDay } ?: return null
        return latestElapsed.label.takeIf { it !in doneSlotsToday }
    }

    /**
     * 手动重新上报应携带的时隙。
     *
     * 服务端只接受配置内且已到点的 slots，空 slot / 未来 slot 都会被
     * 400 SLOT_INVALID 拒绝。尚未到任何节点时返回 null，由调用方提示用户等待。
     */
    fun slotForManualReport(
        slots: List<ReportSlots.Slot>,
        nowMinuteOfDay: Int
    ): ReportSlots.Slot? = slots.lastOrNull { it.minuteOfDay <= nowMinuteOfDay }
}
