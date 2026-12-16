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
        "CONFIG_MISSING"
    )

    fun isNonRetryable(code: String): Boolean = code in NON_RETRYABLE_CODES

    fun shouldRetry(runAttemptCount: Int): Boolean = runAttemptCount < MAX_RETRY_ATTEMPTS

    fun shouldMarkSlotSuccess(slot: String, nowMinute: Int, manual: Boolean): Boolean {
        if (slot.isEmpty()) return false
        val elapsed = ReportSlots.parseOne(slot)?.minuteOfDay?.let { it <= nowMinute } == true
        return !manual || elapsed
    }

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
