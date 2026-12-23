package com.example.callcounter.net

import android.content.Context
import com.example.callcounter.domain.ApkInstallPolicy
import com.example.callcounter.domain.AppUpdatePolicy
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

sealed class ApkDownloadResult {
    data class Success(val apkFile: File) : ApkDownloadResult()
    data class Failure(val message: String) : ApkDownloadResult()
}

/**
 * 在应用内下载 HTTPS APK 到 `cacheDir/updates/`，可选 SHA-256 完整性校验。
 */
object ApkDownloader {

    private const val UPDATES_DIR = "updates"
    private const val APK_NAME = "callpulse-update.apk"
    private const val TEMP_NAME = "callpulse-update.apk.part"
    private const val MAX_APK_BYTES = 80L * 1024 * 1024

    fun download(
        context: Context,
        url: String,
        expectedSha256: String,
        onProgress: (Int) -> Unit
    ): ApkDownloadResult {
        if (!AppUpdatePolicy.isSafeDownloadUrl(url)) {
            return ApkDownloadResult.Failure("下载地址不是安全的 HTTPS 链接")
        }
        val dir = File(context.cacheDir, UPDATES_DIR).apply { mkdirs() }
        val tempFile = File(dir, TEMP_NAME)
        val targetFile = File(dir, APK_NAME)
        tempFile.delete()

        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 60_000
                instanceFollowRedirects = true
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                return ApkDownloadResult.Failure("下载失败（HTTP $code）")
            }
            val totalBytes = connection.contentLengthLong
            if (totalBytes > MAX_APK_BYTES) {
                return ApkDownloadResult.Failure("安装包体积异常，已中止下载")
            }
            if (totalBytes <= 0L) {
                onProgress(-1)
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastReported = -1

            connection.inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count <= 0) break
                        downloaded += count
                        if (downloaded > MAX_APK_BYTES) {
                            tempFile.delete()
                            return ApkDownloadResult.Failure("安装包体积异常，已中止下载")
                        }
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        if (totalBytes > 0) {
                            val percent = ((downloaded * 100) / totalBytes).toInt().coerceIn(0, 100)
                            if (percent != lastReported) {
                                lastReported = percent
                                onProgress(percent)
                            }
                        }
                    }
                    output.flush()
                }
            }

            if (downloaded <= 0L) {
                tempFile.delete()
                return ApkDownloadResult.Failure("下载文件为空")
            }
            val actualHex = digest.digest().joinToString("") { "%02x".format(it) }
            if (!ApkInstallPolicy.matchesSha256(actualHex, expectedSha256)) {
                tempFile.delete()
                return ApkDownloadResult.Failure("安装包校验失败，请重试或使用浏览器下载")
            }
            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            onProgress(100)
            ApkDownloadResult.Success(targetFile)
        } catch (error: IOException) {
            tempFile.delete()
            ApkDownloadResult.Failure(error.message ?: "网络异常，下载失败")
        } catch (error: Exception) {
            tempFile.delete()
            ApkDownloadResult.Failure(error.message ?: "下载失败")
        } finally {
            connection?.disconnect()
        }
    }
}
