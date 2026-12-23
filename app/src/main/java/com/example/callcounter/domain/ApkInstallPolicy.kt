package com.example.callcounter.domain

/**
 * APK 完整性校验纯逻辑：无 Android 依赖，便于 JVM 单测。
 */
object ApkInstallPolicy {

    private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")

    fun isValidSha256(hex: String): Boolean = SHA256_REGEX.matches(hex.trim())

    /**
     * 校验下载文件的 SHA-256 是否与服务端期望值一致。
     * 期望值为空时视为「服务端未下发摘要」，直接放行（兼容旧配置）。
     */
    fun matchesSha256(actualHex: String, expectedHex: String): Boolean {
        val expected = expectedHex.trim()
        if (expected.isEmpty()) return true
        if (!isValidSha256(expected)) return false
        return actualHex.trim().equals(expected, ignoreCase = true)
    }
}
