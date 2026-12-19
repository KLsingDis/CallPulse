package com.example.callcounter.domain

/**
 * 设备标识有效性口径。
 *
 * 部分 ROM / 多开环境会把 ANDROID_ID 返回成空串或 16 个 0，若直接上报会被服务端
 * 当成同一台设备，甚至触发同账号旧设备令牌被互相注销。有效性判断收口在这里，
 * 异常值由本地持久化 UUID 兜底。
 */
object DeviceIdentityPolicy {

    private val ALL_ZERO = Regex("^0+$")

    fun isUsable(raw: String?): Boolean {
        val value = raw?.trim().orEmpty()
        if (value.length !in 8..64) return false
        if (ALL_ZERO.matches(value)) return false
        return true
    }
}
