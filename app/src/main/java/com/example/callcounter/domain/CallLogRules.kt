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
 * @param windowStartMinuteOfDay 只统计当天该分钟数及之后的通话（0–1439）。
 *        与 [windowEndMinuteOfDay] 同时为 null 表示不限时段（全天口径）。
 * @param windowEndMinuteOfDay 只统计当天该分钟数及之前的通话（0–1439）。
 *
 * 时段的语义是**统计口径**而不是「上报窗口」：门店关心的是「上班时间打了多少
 * 工作电话」，把晚上九点的私人通话算进去会虚高。2026-11-30 店长需求。
 */
data class CallLogRules(
    val dedupMinutes: Int = 5,
    val filterShortNumbers: Boolean = true,
    val shortNumberThreshold: Int = 7,
    val windowStartMinuteOfDay: Int? = null,
    val windowEndMinuteOfDay: Int? = null
) {
    /** 是否限制了统计时段。 */
    val hasWindow: Boolean
        get() = windowStartMinuteOfDay != null && windowEndMinuteOfDay != null
}

