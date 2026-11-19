package com.example.callcounter.data.model

import org.json.JSONObject

data class ReportPayload(
    val person: String,
    val date: String,
    val outgoing: Int,
    val incoming: Int,
    val deviceId: String,
    val appVersion: String,
    val reportedAt: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("person", person)
        put("date", date)
        put("outgoing", outgoing)
        put("incoming", incoming)
        put("device_id", deviceId)
        put("app_version", appVersion)
        put("reported_at", reportedAt)
    }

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
                    reportedAt = json.optString("reported_at")
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}
