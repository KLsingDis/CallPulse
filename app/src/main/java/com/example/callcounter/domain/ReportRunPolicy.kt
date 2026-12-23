package com.example.callcounter.domain

import com.example.callcounter.data.model.ReportPayload

/** 上报执行策略的纯函数，统一 Worker 重试/成功标记/待补发筛选口径。 */
object ReportRunPolicy {

    const val MAX_RETRY_ATTEMPTS = 9

    private val NON_RETRYABLE_CODES = setOf(
        "DATE_NOT_TODAY",
        "SLOT_INVALID",
        "PHONE_UNBOUND",
        "ACCOUNT_DISABLED",
        "PHONE_INVALID",
        "CONFIG_MISSING",
        "APP_UPDATE_REQUIRED"
    )

    fun isNonRetryable(code: String): Boolean = code in NON_RETRYABLE_CODES

    fun shouldRetry(runAttemptCount: Int): Boolean = runAttemptCount < MAX_RETRY_ATTEMPTS

    fun isSlotElapsed(slot: String, nowMinute: Int): Boolean =
        slot.isNotEmpty() &&
            ReportSlots.parseOne(slot)?.minuteOfDay?.let { it <= nowMinute } == true

    /**
     * 只接受“在配置内且已到点”的请求时隙。
     *
     * WorkManager / 旧版周期任务可能把未来时隙提前送达；提前发送会用当前数量
     * 占住未来时隙并把它标记为今日完成，真正到点时反而跳过。
     */
    fun eligibleRequestedSlot(
        requestedSlot: String,
        activeSlots: List<ReportSlots.Slot>,
        nowMinute: Int
    ): String = if (
        requestedSlot.isNotEmpty() &&
        activeSlots.any { it.label == requestedSlot } &&
        isSlotElapsed(requestedSlot, nowMinute)
    ) {
        requestedSlot
    } else {
        ""
    }

    fun shouldMarkSlotSuccess(slot: String, nowMinute: Int): Boolean =
        isSlotElapsed(slot, nowMinute)

    /** 待补发队列只重发今日、且不与当前即将发送的 slot 重复的条数。 */
    fun pendingToResend(
        pending: List<ReportPayload>,
        today: String,
        currentSlot: String
    ): List<ReportPayload> = pending.filter { item ->
        if (item.date != today) return@filter false
        currentSlot.isEmpty() || item.slot != currentSlot
    }
}
