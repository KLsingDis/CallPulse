package com.example.callcounter.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReportConfigTest {

    private fun config(
        person: String = "张三",
        botMode: Boolean = false,
        webhookUrl: String = "",
        serverUrl: String = "https://api.example.com/",
        token: String = "token"
    ) = ReportConfig.fromInput(person, botMode, webhookUrl, serverUrl, token)

    @Test
    fun `normalizes input whitespace and trailing slash`() {
        val normalized = config(
            person = " 张三 ",
            serverUrl = " https://api.example.com/// ",
            token = " token "
        )
        assertEquals("张三", normalized.person)
        assertEquals("https://api.example.com", normalized.serverUrl)
        assertEquals("token", normalized.token)
    }

    @Test
    fun `server mode requires person server url and token`() {
        assertEquals(
            ReportConfigError.PERSON_REQUIRED,
            ReportConfigValidator.validate(config(person = "  "), debuggable = true)
        )
        assertEquals(
            ReportConfigError.SERVER_CONFIG_REQUIRED,
            ReportConfigValidator.validate(config(serverUrl = ""), debuggable = true)
        )
        assertEquals(
            ReportConfigError.SERVER_CONFIG_REQUIRED,
            ReportConfigValidator.validate(config(token = ""), debuggable = true)
        )
    }

    @Test
    fun `bot mode requires webhook but not server url or token`() {
        val valid = config(
            botMode = true,
            webhookUrl = "https://open.feishu.cn/open-apis/bot/v2/hook/x",
            serverUrl = "",
            token = ""
        )
        assertNull(ReportConfigValidator.validate(valid, debuggable = false))

        assertEquals(
            ReportConfigError.WEBHOOK_REQUIRED,
            ReportConfigValidator.validate(
                config(botMode = true, webhookUrl = " "),
                debuggable = true
            )
        )
    }

    @Test
    fun `rejects unknown url schemes`() {
        assertEquals(
            ReportConfigError.URL_INVALID,
            ReportConfigValidator.validate(
                config(serverUrl = "ftp://example.com"),
                debuggable = true
            )
        )
    }

    @Test
    fun `release mode requires https but debug allows http`() {
        val http = config(serverUrl = "http://10.0.0.2:8000")
        assertEquals(
            ReportConfigError.HTTPS_REQUIRED,
            ReportConfigValidator.validate(http, debuggable = false)
        )
        assertNull(ReportConfigValidator.validate(http, debuggable = true))
    }
}
