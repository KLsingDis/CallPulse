package com.example.callcounter.domain

/** 上报表单输入（已做 trim / 去尾斜杠归一化）。 */
data class ReportConfig(
    val person: String,
    val botMode: Boolean,
    val webhookUrl: String,
    val serverUrl: String,
    val token: String
) {
    companion object {
        fun fromInput(
            person: String,
            botMode: Boolean,
            webhookUrl: String,
            serverUrl: String,
            token: String
        ): ReportConfig = ReportConfig(
            person = person.trim(),
            botMode = botMode,
            webhookUrl = webhookUrl.trim(),
            serverUrl = serverUrl.trim().trimEnd('/'),
            token = token.trim()
        )
    }
}

enum class ReportConfigError {
    PERSON_REQUIRED,
    WEBHOOK_REQUIRED,
    SERVER_CONFIG_REQUIRED,
    URL_INVALID,
    HTTPS_REQUIRED
}

/**
 * 上报配置校验的唯一入口。
 *
 * 设置页“保存”和“立即上报”原先各自复制了一份校验，容易一处改一处漏；
 * 这里收口成纯函数，Activity 只负责把错误码映射成提示文案。
 */
object ReportConfigValidator {

    fun validatePhone(raw: String): String? {
        val phone = raw.trim()
        if (phone.isEmpty()) return "请输入手机号"
        if (!PhoneNumber.isValid(phone)) return "请输入正确的 11 位手机号"
        return null
    }

    fun validate(config: ReportConfig, debuggable: Boolean): ReportConfigError? {
        if (config.person.isEmpty()) return ReportConfigError.PERSON_REQUIRED
        if (config.botMode) {
            if (config.webhookUrl.isEmpty()) return ReportConfigError.WEBHOOK_REQUIRED
        } else if (config.serverUrl.isEmpty() || config.token.isEmpty()) {
            return ReportConfigError.SERVER_CONFIG_REQUIRED
        }

        val target = if (config.botMode) config.webhookUrl else config.serverUrl
        if (!target.startsWith("https://") && !target.startsWith("http://")) {
            return ReportConfigError.URL_INVALID
        }
        if (!debuggable && !target.startsWith("https://")) {
            return ReportConfigError.HTTPS_REQUIRED
        }
        return null
    }
}
