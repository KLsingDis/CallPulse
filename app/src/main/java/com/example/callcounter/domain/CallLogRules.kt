package com.example.callcounter.domain

/** 通话记录类型，与 [android.provider.CallLog.Calls] 中的常量保持一致。 */
object CallTypes {
    const val INCOMING = 1
    const val OUTGOING = 2
}

/**
 * 统计口径。所有过滤、去重行为都必须由这里驱动，禁止在查询或 UI 层重复实现。
 *
 * @param dedupMinutes 同一「类型 + 号码」在该窗口内的重复记录只计一次。
 * @param filterShortNumbers 是否过滤短号。
 * @param shortNumberThreshold 短号阈值，号码数字位数小于该值即视为短号。
 */
data class CallLogRules(
    val dedupMinutes: Int = 5,
    val filterShortNumbers: Boolean = true,
    val shortNumberThreshold: Int = 7
)
