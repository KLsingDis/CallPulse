package com.example.callcounter.data.model

import org.json.JSONObject

/**
 * 服务端下发的应用更新策略（通过 `/api/v1/callpulse/config` 与 `/bind` 增量返回）。
 */
data class AppUpdateInfo(
    val latestVersion: String = "",
    val latestVersionCode: Int = 0,
    val minVersion: String = "",
    val minVersionCode: Int = 0,
    val downloadUrl: String = "",
    val releaseNotes: String = "",
    val apkSha256: String = ""
) {
    fun toJsonString(): String = JSONObject().apply {
        put("latest_version", latestVersion)
        put("latest_version_code", latestVersionCode)
        put("min_version", minVersion)
        put("min_version_code", minVersionCode)
        put("download_url", downloadUrl)
        put("release_notes", releaseNotes)
        put("apk_sha256", apkSha256)
    }.toString()

    companion object {
        fun fromJson(json: JSONObject?): AppUpdateInfo? {
            if (json == null) return null
            val info = AppUpdateInfo(
                latestVersion = json.optString("latest_version").trim(),
                latestVersionCode = json.optInt("latest_version_code", 0).coerceAtLeast(0),
                minVersion = json.optString("min_version").trim(),
                minVersionCode = json.optInt("min_version_code", 0).coerceAtLeast(0),
                downloadUrl = json.optString("download_url").trim(),
                releaseNotes = json.optString("release_notes").trim(),
                apkSha256 = json.optString("apk_sha256").trim().lowercase()
            )
            return if (
                info.latestVersionCode > 0 ||
                info.minVersionCode > 0 ||
                info.downloadUrl.isNotEmpty()
            ) {
                info
            } else {
                null
            }
        }

        fun fromJsonString(raw: String): AppUpdateInfo? {
            if (raw.isBlank()) return null
            return runCatching { fromJson(JSONObject(raw)) }.getOrNull()
        }
    }
}
