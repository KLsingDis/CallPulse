package com.example.callcounter.data.model

import org.json.JSONObject

data class ReportPayload(
    val person: String,
    val date: String,
    val outgoing: Int,
    val incoming: Int,
    val deviceId: String,
    val appVersion: String,
    val reportedAt: String,
    /** 本次上报属于哪个节点（"10:30"）；空 = 手工立即上报或老版本。 */
    val slot: String = "",
    /** 本次统计的工作时段起（"09:30"）；空 = 全天口径。 */
    val windowStart: String = "",
    /** 本次统计的工作时段止（"18:30"）；空 = 全天口径。 */
    val windowEnd: String = ""
) {
    /** 纯字段表：只包含聚合统计字段，便于单元测试确认未夹带号码/明细。 */
    fun toFields(): Map<String, Any> = buildMap {
        put("person", person)
        put("date", date)
        put("outgoing", outgoing)
        put("incoming", incoming)
        put("device_id", deviceId)
        put("app_version", appVersion)
        put("reported_at", reportedAt)
        // 服务端（core/activity_service.py）按 slot 做幂等并留痕；
        // 老服务端会忽略这几个字段（pydantic extra=ignore），不会报错。
        if (slot.isNotEmpty()) put("slot", slot)
        if (windowStart.isNotEmpty()) put("window_start", windowStart)
        if (windowEnd.isNotEmpty()) put("window_end", windowEnd)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        for ((key, value) in toFields()) {
            put(key, value)
        }
    }

    /** 本地队列持久化前移除身份字段（手机号由 Keystore 加密的 boundPhone 单独提供）。 */
    fun withoutPerson(): ReportPayload = copy(person = "")

    fun toJsonString(): String = toJson().toString()

    companion object {
        fun fromJsonString(value: String): ReportPayload? {
            return try {
                val json = JSONObject(value)
                ReportPayload(
                    person = json.getString("person"),
                    date = json.getString("date"),
                    outgoing = json.getInt("outgoing"),
                    incoming = json.optInt("incoming", 0),
                    deviceId = json.optString("device_id"),
                    appVersion = json.optString("app_version"),
                    reportedAt = json.optString("reported_at"),
                    slot = json.optString("slot"),
                    windowStart = json.optString("window_start"),
                    windowEnd = json.optString("window_end")
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}
