package com.example.callcounter.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportPayloadSecurityTest {

    @Test
    fun payloadContainsOnlyAggregateFields() {
        val payload = ReportPayload(
            person = "张三",
            date = "2026-12-16",
            outgoing = 12,
            incoming = 3,
            deviceId = "device-12345678",
            appVersion = "1.4.0",
            reportedAt = "2026-12-16T18:30:00+08:00",
            slot = "18:30",
            windowStart = "09:30",
            windowEnd = "18:30"
        )
        val fields = payload.toFields()
        val keys = fields.keys
        val allowed = setOf(
            "person",
            "date",
            "outgoing",
            "incoming",
            "device_id",
            "app_version",
            "reported_at",
            "slot",
            "window_start",
            "window_end"
        )
        assertTrue(keys.isNotEmpty())
        assertTrue(keys.all { it in allowed })
        assertFalse(keys.any { it.contains("phone", ignoreCase = true) })
        assertFalse(keys.any { it.contains("number", ignoreCase = true) })
        assertFalse(keys.any { it.contains("call", ignoreCase = true) })
        assertEquals(12, fields["outgoing"])
        assertEquals(3, fields["incoming"])
    }

    @Test
    fun omittedSlotsAreNotSerialized() {
        val payload = ReportPayload(
            person = "张三",
            date = "2026-12-16",
            outgoing = 1,
            incoming = 0,
            deviceId = "device-12345678",
            appVersion = "1.4.0",
            reportedAt = "2026-12-16T18:30:00+08:00"
        )
        val fields = payload.toFields()
        assertFalse(fields.containsKey("slot"))
        assertFalse(fields.containsKey("window_start"))
        assertFalse(fields.containsKey("window_end"))
    }
}
