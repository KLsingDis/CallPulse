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
}
