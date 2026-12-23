package com.example.callcounter.net

import com.example.callcounter.BuildConfig
import com.example.callcounter.data.model.AppUpdateInfo
import com.example.callcounter.data.model.ReportPayload
import com.example.callcounter.data.model.ScopeOverview
import com.example.callcounter.data.model.ScopeOverviewMember
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class SendResult(
    val success: Boolean,
    val message: String,
    val code: String = ""
)

data class BindResult(
    val success: Boolean,
    val message: String = "",
    val code: String = "",
    val username: String = "",
    val displayName: String = "",
    val storeName: String = "",
    val slots: List<String> = emptyList(),
    val workStart: String = "",
    val workEnd: String = "",
    val onlyWorkHours: Boolean = true,
    /** SaaS 下发设备级凭证后返回；旧服务端为空时回退应用 key 兼容。 */
    val deviceToken: String = "",
    val role: String = "",
    val roleLabel: String = "",
    val appUpdate: AppUpdateInfo? = null
)

data class ScopeOverviewResult(
    val success: Boolean,
    val message: String = "",
    val code: String = "",
    val overview: ScopeOverview? = null,
    val rawResponse: String = ""
)

object ReportClient {

    fun bind(
        phone: String,
        password: String,
        deviceId: String,
        appVersion: String,
        baseUrl: String = BuildConfig.SAAS_BASE_URL,
        appVersionCode: Int = BuildConfig.VERSION_CODE
    ): BindResult {
        val base = normalizeBase(baseUrl)
        if (base.isEmpty()) {
            return BindResult(false, "服务配置异常，请联系管理员", "CONFIG_MISSING")
        }
        val body = JSONObject().apply {
            put("phone", phone)
            put("password", password)
            put("device_id", deviceId)
            put("app_version", appVersion)
            put("app_version_code", appVersionCode)
        }
        val response = postRaw(
            url = "$base/api/v1/callpulse/bind",
            body = body,
            token = "",
            extraHeaders = versionHeaders(appVersion, appVersionCode)
        )
        return parseBindResponse(response.code, response.body, response.error)
    }

    fun fetchConfig(
        deviceToken: String,
        baseUrl: String = BuildConfig.SAAS_BASE_URL,
        appVersion: String = BuildConfig.VERSION_NAME,
        appVersionCode: Int = BuildConfig.VERSION_CODE
    ): BindResult {
        val base = normalizeBase(baseUrl)
        if (base.isEmpty() || deviceToken.isBlank()) {
            return BindResult(false, "设备绑定已失效，请重新绑定", "CONFIG_MISSING")
        }
        val response = getRaw(
            url = "$base/api/v1/callpulse/config",
            token = deviceToken,
            extraHeaders = versionHeaders(appVersion, appVersionCode)
        )
        return parseBindResponse(response.code, response.body, response.error)
    }

    fun fetchScopeOverview(
        deviceToken: String,
        baseUrl: String = BuildConfig.SAAS_BASE_URL
    ): ScopeOverviewResult {
        val base = normalizeBase(baseUrl)
        if (base.isEmpty() || deviceToken.isBlank()) {
            return ScopeOverviewResult(false, "设备绑定已失效，请重新绑定", "DEVICE_TOKEN_MISSING")
        }
        val response = getRaw("$base/api/v1/callpulse/overview", deviceToken)
        return parseScopeOverviewResponse(response.code, response.body, response.error)
    }

    fun sendTodayReport(
        phone: String,
        payload: ReportPayload,
        baseUrl: String = BuildConfig.SAAS_BASE_URL,
        deviceToken: String = ""
    ): SendResult {
        val base = normalizeBase(baseUrl)
        val bearer = deviceToken.trim()
        if (base.isEmpty() || bearer.isBlank()) {
            return SendResult(false, "设备绑定已失效，请重新绑定", "DEVICE_TOKEN_MISSING")
        }
        val body = JSONObject().apply {
            put("phone", phone)
            put("date", payload.date)
            put("outgoing", payload.outgoing)
            put("incoming", payload.incoming)
            put("slot", payload.slot)
            put("device_id", payload.deviceId)
            put("app_version", payload.appVersion)
            put("app_version_code", BuildConfig.VERSION_CODE)
            put("reported_at", payload.reportedAt)
            if (payload.windowStart.isNotEmpty()) put("window_start", payload.windowStart)
            if (payload.windowEnd.isNotEmpty()) put("window_end", payload.windowEnd)
        }
        val response = postRaw(
            url = "$base/api/v1/callpulse/reports",
            body = body,
            token = bearer,
            extraHeaders = versionHeaders(payload.appVersion, BuildConfig.VERSION_CODE)
        )
        return parseTodayResponse(response.code, response.body, response.error)
    }

    /** 兼容旧接口的测试/迁移能力，新的手机号绑定流程不调用它。 */
    fun send(serverUrl: String, token: String, payload: ReportPayload): SendResult {
        val base = normalizeBase(serverUrl)
        if (base.isEmpty()) return SendResult(false, "服务器地址必须以 https:// 开头（本机调试除外）")

        val body = payload.toJson()
        return postJson(
            url = "$base/api/v1/reports",
            body = body,
            token = token
        )
    }

    /** HTTPS 强制；仅允许本机/模拟器调试地址使用明文 HTTP。 */
    fun isAllowedUrl(url: String): Boolean {
        val value = url.trim()
        if (value.startsWith("https://", ignoreCase = true)) return true
        return value.startsWith("http://localhost", ignoreCase = true) ||
            value.startsWith("http://127.0.0.1", ignoreCase = true) ||
            value.startsWith("http://10.0.2.2", ignoreCase = true)
    }

    private fun normalizeBase(raw: String): String {
        val base = raw.trim().trimEnd('/')
        if (base.isEmpty()) return ""
        return if (isAllowedUrl(base)) base else ""
    }

    private data class RawResponse(
        val code: Int,
        val body: String,
        val error: String = ""
    )

    private fun versionHeaders(appVersion: String, appVersionCode: Int): Map<String, String> =
        buildMap {
            if (appVersion.isNotBlank()) put("X-App-Version", appVersion.trim())
            if (appVersionCode > 0) put("X-App-Version-Code", appVersionCode.toString())
        }

    private fun postRaw(
        url: String,
        body: JSONObject,
        token: String,
        extraHeaders: Map<String, String> = emptyMap()
    ): RawResponse {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 20_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                if (token.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
                extraHeaders.forEach { (key, value) -> setRequestProperty(key, value) }
            }
            connection.outputStream.use { output ->
                output.write(body.toString().toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            RawResponse(code, response)
        } catch (error: IOException) {
            RawResponse(0, "", error.message ?: "网络错误")
        } catch (error: Exception) {
            RawResponse(0, "", error.message ?: "请求失败")
        } finally {
            connection?.disconnect()
        }
    }

    private fun getRaw(
        url: String,
        token: String,
        extraHeaders: Map<String, String> = emptyMap()
    ): RawResponse {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("Accept", "application/json")
                if (token.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
                extraHeaders.forEach { (key, value) -> setRequestProperty(key, value) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            RawResponse(code, response)
        } catch (error: IOException) {
            RawResponse(0, "", error.message ?: "网络错误")
        } catch (error: Exception) {
            RawResponse(0, "", error.message ?: "请求失败")
        } finally {
            connection?.disconnect()
        }
    }

    internal fun parseBindResponse(
        code: Int,
        response: String,
        transportError: String = ""
    ): BindResult {
        if (transportError.isNotEmpty()) {
            return BindResult(false, transportError, "NETWORK_ERROR")
        }
        val json = runCatching { JSONObject(response) }.getOrNull()
            ?: return BindResult(false, "服务端返回异常", "INVALID_RESPONSE")
        val success = code in 200..299 && json.optBoolean("success", false)
        if (!success) {
            return BindResult(
                success = false,
                message = extractErrorMessage(json, code),
                code = json.optString("code")
            )
        }
        val account = json.optJSONObject("account") ?: JSONObject()
        val config = json.optJSONObject("config") ?: JSONObject()
        val slots = mutableListOf<String>()
        val rawSlots = config.optJSONArray("slots")
        if (rawSlots != null) {
            for (index in 0 until rawSlots.length()) {
                val item = rawSlots.optString(index).trim()
                if (item.isNotEmpty()) slots.add(item)
            }
        }
        return BindResult(
            success = true,
            username = account.optString("username"),
            displayName = account.optString("display_name"),
            storeName = account.optString("store_name"),
            slots = slots,
            workStart = config.optString("work_start"),
            workEnd = config.optString("work_end"),
            onlyWorkHours = config.optBoolean("only_work_hours", false),
            deviceToken = json.optString("device_token"),
            role = account.optString("role"),
            roleLabel = account.optString("role_label"),
            appUpdate = AppUpdateInfo.fromJson(json.optJSONObject("app_update"))
        )
    }

    internal fun parseScopeOverviewResponse(
        code: Int,
        response: String,
        transportError: String = ""
    ): ScopeOverviewResult {
        if (transportError.isNotEmpty()) {
            return ScopeOverviewResult(false, transportError, "NETWORK_ERROR")
        }
        val json = runCatching { JSONObject(response) }.getOrNull()
            ?: return ScopeOverviewResult(
                false,
                if (code == 0) "网络错误" else "服务端返回异常",
                "INVALID_RESPONSE"
            )
        if (code !in 200..299 || !json.optBoolean("success", false)) {
            return ScopeOverviewResult(
                success = false,
                message = extractErrorMessage(json, code),
                code = json.optString("code")
            )
        }
        val scope = json.optJSONObject("scope")
        val summary = json.optJSONObject("summary")
        if (scope == null || summary == null) {
            return ScopeOverviewResult(false, "服务端返回异常", "INVALID_RESPONSE")
        }
        val missingNames = mutableListOf<String>()
        json.optJSONArray("missing_names")?.let { array ->
            for (index in 0 until array.length()) {
                val name = array.optString(index).trim()
                if (name.isNotEmpty()) missingNames.add(name)
            }
        }
        val members = mutableListOf<ScopeOverviewMember>()
        json.optJSONArray("members")?.let { array: JSONArray ->
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val name = item.optString("display_name").trim()
                if (name.isEmpty()) continue
                members.add(
                    ScopeOverviewMember(
                        displayName = name,
                        isMe = item.optBoolean("is_me", false),
                        callOutgoing = item.optInt("call_outgoing", 0),
                        callIncoming = item.optInt("call_incoming", 0),
                        reported = item.optBoolean("reported", false),
                        updatedAt = item.optString("updated_at"),
                        auntShareCount = item.optInt("aunt_share_count", 0)
                    )
                )
            }
        }
        val overview = ScopeOverview(
            date = json.optString("date"),
            role = json.optString("role"),
            roleLabel = json.optString("role_label"),
            scopeKind = scope.optString("kind"),
            scopeLabel = scope.optString("label"),
            memberCount = scope.optInt("member_count", 0),
            noticeCode = scope.optString("notice_code"),
            totalCallOutgoing = summary.optInt("total_call_outgoing", 0),
            totalCallIncoming = summary.optInt("total_call_incoming", 0),
            totalAuntShare = summary.optInt("total_aunt_share", 0),
            staffTotal = summary.optInt("staff_total", 0),
            reportedTotal = summary.optInt("reported_total", 0),
            missingTotal = summary.optInt("missing_total", 0),
            missingNames = missingNames,
            members = members,
            serverTime = json.optString("server_time")
        )
        return ScopeOverviewResult(
            success = true,
            overview = overview,
            rawResponse = response
        )
    }

    internal fun parseTodayResponse(
        code: Int,
        response: String,
        transportError: String = ""
    ): SendResult {
        if (transportError.isNotEmpty()) {
            return SendResult(false, transportError, "NETWORK_ERROR")
        }
        val json = runCatching { JSONObject(response) }.getOrNull()
            ?: return SendResult(code in 200..299, "HTTP $code")
        if (code !in 200..299 || !json.optBoolean("success", false)) {
            return SendResult(
                success = false,
                message = extractErrorMessage(json, code),
                code = json.optString("code")
            )
        }
        return SendResult(true, "HTTP $code")
    }

    private fun extractErrorMessage(json: JSONObject, code: Int): String {
        val message = json.optString("error")
        if (message.isNotBlank()) return message
        val detail = json.optString("detail")
        if (detail.isNotBlank()) return detail
        val msg = json.optString("msg")
        if (msg.isNotBlank()) return msg
        return if (code == 0) "网络错误" else "HTTP $code"
    }

    /**
     * Legacy Feishu webhook sender kept for compatibility with old installations/tests.
     */
    fun sendToBot(webhookUrl: String, payload: ReportPayload): SendResult {
        val url = normalizeBase(webhookUrl)
        if (url.isEmpty()) return SendResult(false, "群机器人 webhook 地址为空或格式不正确")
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
