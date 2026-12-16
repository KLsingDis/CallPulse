package com.example.callcounter.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportClientTest {

    @Test
    fun `parseServerResponse succeeds when synced without errors`() {
        val result = ReportClient.parseServerResponse(
            200,
            """{"success":true,"synced":1,"unmatched":[],"errors":[]}"""
        )
        assertTrue(result.success)
    }

    @Test
    fun `parseServerResponse fails when account is unmatched`() {
        val result = ReportClient.parseServerResponse(
            200,
            """{"success":true,"synced":0,"unmatched":["13800138000"],"errors":[]}"""
        )
        assertFalse(result.success)
        assertTrue(result.message.contains("13800138000"))
    }

    @Test
    fun `parseServerResponse fails when errors array is non-empty`() {
        val result = ReportClient.parseServerResponse(
            200,
            """{"success":true,"synced":0,"unmatched":[],"errors":[{"index":0,"error":"日期格式应为 YYYY-MM-DD"}]}"""
        )
        assertFalse(result.success)
        assertTrue(result.message.contains("日期格式应为 YYYY-MM-DD"))
    }

    @Test
    fun `parseServerResponse stays compatible with plain ok response`() {
        val result = ReportClient.parseServerResponse(200, "ok")
        assertTrue(result.success)
    }

    @Test
    fun `parseBindResponse parses account and slots`() {
        val result = ReportClient.parseBindResponse(
            200,
            """
            {
              "success": true,
              "account": {
                "username": "13800138000",
                "display_name": "张三",
                "store_name": "A店"
              },
              "config": {
                "slots": ["11:00", "15:00", "18:00"],
                "work_start": "09:30",
                "work_end": "18:30",
                "only_work_hours": true
              }
            }
            """.trimIndent()
        )
        assertTrue(result.success)
        assertTrue(result.username == "13800138000")
        assertTrue(result.displayName == "张三")
        assertTrue(result.storeName == "A店")
        assertTrue(result.slots == listOf("11:00", "15:00", "18:00"))
    }

    @Test
    fun `parseBindResponse surfaces phone unbound error`() {
        val result = ReportClient.parseBindResponse(
            404,
            """{"success":false,"code":"PHONE_UNBOUND","error":"未找到手机号对应的账号"}"""
        )
        assertFalse(result.success)
        assertTrue(result.code == "PHONE_UNBOUND")
        assertTrue(result.message.contains("未找到手机号"))
    }

    @Test
    fun `parseTodayResponse rejects non today date code`() {
        val result = ReportClient.parseTodayResponse(
            400,
            """{"success":false,"code":"DATE_NOT_TODAY","error":"只接受今日数据"}"""
        )
        assertFalse(result.success)
        assertTrue(result.code == "DATE_NOT_TODAY")
    }

    @Test
    fun `parseTodayResponse accepts success`() {
        val result = ReportClient.parseTodayResponse(
            200,
            """{"success":true,"synced":1,"slot":"11:00"}"""
        )
        assertTrue(result.success)
    }

    @Test
    fun `allows only https or local debug urls`() {
        assertTrue(ReportClient.isAllowedUrl("https://www.jzpd.cloud"))
        assertTrue(ReportClient.isAllowedUrl("http://localhost:8000"))
        assertTrue(ReportClient.isAllowedUrl("http://127.0.0.1:8000"))
        assertTrue(ReportClient.isAllowedUrl("http://10.0.2.2:8000"))
        assertFalse(ReportClient.isAllowedUrl("http://example.com"))
        assertFalse(ReportClient.isAllowedUrl("http://192.168.1.10:8000"))
        assertFalse(ReportClient.isAllowedUrl("ftp://example.com"))
        assertFalse(ReportClient.isAllowedUrl(""))
    }
}
