package com.example.callcounter.net

import com.example.callcounter.data.model.ReportPayload
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class SendResult(
    val success: Boolean,
    val message: String
)

object ReportClient {

    fun send(serverUrl: String, token: String, payload: ReportPayload): SendResult {
        val base = serverUrl.trim().trimEnd('/')
        if (base.isEmpty()) return SendResult(false, "服务器地址为空")
        if (!base.startsWith("https://") && !base.startsWith("http://")) {
            return SendResult(false, "服务器地址必须以 https:// 或 http:// 开头")
        }

        val body = payload.toJson()
        return postJson(
            url = "$base/api/v1/reports",
            body = body,
            token = token
        )
    }

    /**
     * Send a text message to a Feishu custom group-bot webhook.
     *
     * The self-built bot in the same group receives this message through
     * im.message.receive_v1 (it must have the "receive messages from other
     * bots" scope) and writes it to the monthly sheet.
     */
    fun sendToBot(webhookUrl: String, payload: ReportPayload): SendResult {
        val url = webhookUrl.trim()
        if (url.isEmpty()) return SendResult(false, "群机器人 webhook 地址为空")
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            return SendResult(false, "webhook 地址必须以 https:// 或 http:// 开头")
        }
        val body = JSONObject().apply {
            put("msg_type", "text")
            put(
                "content",
                JSONObject().put("text", "[callpulse] " + payload.toJsonString())
            )
        }
        return postJson(url = url, body = body, token = null, feishuWebhook = true)
    }

    private fun postJson(
        url: String,
        body: JSONObject,
        token: String?,
        feishuWebhook: Boolean = false
    ): SendResult {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 20_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                if (!token.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
            }
            connection.outputStream.use { output ->
                output.write(body.toString().toByteArray(Charsets.UTF_8))
            }

            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

            if (code !in 200..299) {
                return SendResult(false, parseError(response) ?: "HTTP $code")
            }
            if (!feishuWebhook) {
                return parseServerResponse(code, response)
            }

            val json = runCatching { JSONObject(response) }.getOrNull()
                ?: return SendResult(false, "机器人返回了非 JSON 内容")
            val resultCode = when {
                json.has("code") -> json.optInt("code", -1)
                json.has("StatusCode") -> json.optInt("StatusCode", -1)
                else -> 0
            }
            if (resultCode == 0) {
                SendResult(true, "HTTP $code")
            } else {
                val message = json.optString("msg")
                    .ifBlank { json.optString("StatusMessage") }
                    .ifBlank { "机器人返回错误码 $resultCode" }
                SendResult(false, message)
            }
        } catch (error: IOException) {
            SendResult(false, error.message ?: "网络错误")
        } catch (error: Exception) {
            SendResult(false, error.message ?: "上报失败")
        } finally {
            connection?.disconnect()
        }
    }

    internal fun parseServerResponse(code: Int, response: String): SendResult {
        val json = runCatching { JSONObject(response) }.getOrNull()
            ?: return SendResult(true, "HTTP $code")

        if (json.has("success") && !json.optBoolean("success", true)) {
            val message = parseError(response) ?: "服务端拒绝上报"
            return SendResult(false, message)
        }
        if (json.has("ok") && !json.optBoolean("ok", true)) {
            val message = parseError(response) ?: "服务端拒绝上报"
            return SendResult(false, message)
        }

        val unmatched = json.optJSONArray("unmatched")
        if (unmatched != null && unmatched.length() > 0) {
            val names = (0 until unmatched.length())
                .mapNotNull { index -> unmatched.optString(index).takeIf { it.isNotBlank() } }
            val label = if (names.isNotEmpty()) names.joinToString("、") else "当前账号"
            return SendResult(false, "系统账号未匹配：$label")
        }

        val errors = json.optJSONArray("errors")
        if (errors != null && errors.length() > 0) {
            val firstError = errors.optJSONObject(0)?.optString("error")
                ?.takeIf { it.isNotBlank() }
                ?: "上报数据校验失败"
            return SendResult(false, firstError)
        }

        return SendResult(true, "HTTP $code")
    }

    private fun parseError(body: String): String? {
        if (body.isBlank()) return null
        return try {
            val json = JSONObject(body)
            when {
                json.has("detail") -> json.optString("detail")
                json.has("error") -> json.optString("error")
                json.has("msg") -> json.optString("msg")
                else -> body.take(200)
            }.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            body.take(200)
        }
    }
}
