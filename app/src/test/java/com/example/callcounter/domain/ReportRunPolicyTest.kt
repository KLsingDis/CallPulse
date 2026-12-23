package com.example.callcounter.domain

import com.example.callcounter.data.model.ReportPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportRunPolicyTest {

    private fun payload(slot: String, date: String = "2026-12-16") = ReportPayload(
        person = "",
        date = date,
        outgoing = 1,
        incoming = 0,
        deviceId = "device-12345678",
        appVersion = "1.9.0",
        reportedAt = "2026-12-16T11:00:00+08:00",
        slot = slot
    )

    @Test
    fun `non retryable codes are recognized`() {
        assertTrue(ReportRunPolicy.isNonRetryable("DATE_NOT_TODAY"))
        assertTrue(ReportRunPolicy.isNonRetryable("SLOT_INVALID"))
        assertTrue(ReportRunPolicy.isNonRetryable("PHONE_UNBOUND"))
        assertTrue(ReportRunPolicy.isNonRetryable("APP_UPDATE_REQUIRED"))
        assertFalse(ReportRunPolicy.isNonRetryable(""))
        assertFalse(ReportRunPolicy.isNonRetryable("NETWORK_ERROR"))
    }

    @Test
    fun `retry cap allows bounded background retries`() {
        assertTrue(ReportRunPolicy.shouldRetry(0))
        assertTrue(ReportRunPolicy.shouldRetry(ReportRunPolicy.MAX_RETRY_ATTEMPTS - 1))
        assertFalse(ReportRunPolicy.shouldRetry(ReportRunPolicy.MAX_RETRY_ATTEMPTS))
    }

    @Test
    fun `slot success only marks elapsed slots`() {
        assertFalse(ReportRunPolicy.shouldMarkSlotSuccess("", 800))
        assertFalse(ReportRunPolicy.shouldMarkSlotSuccess("15:00", 14 * 60))
        assertTrue(ReportRunPolicy.shouldMarkSlotSuccess("15:00", 15 * 60))
        assertTrue(ReportRunPolicy.shouldMarkSlotSuccess("11:00", 12 * 60))
    }

    @Test
    fun `requested slot must be configured and elapsed`() {
        val slots = ReportSlots.parse("11:00,15:00,18:00")
        assertEquals(
            "",
            ReportRunPolicy.eligibleRequestedSlot(
                requestedSlot = "18:00",
                activeSlots = slots,
                nowMinute = 16 * 60 + 55
            )
        )
        assertEquals(
            "18:00",
            ReportRunPolicy.eligibleRequestedSlot(
                requestedSlot = "18:00",
                activeSlots = slots,
                nowMinute = 18 * 60
            )
        )
        assertEquals(
            "",
            ReportRunPolicy.eligibleRequestedSlot(
                requestedSlot = "12:00",
                activeSlots = slots,
                nowMinute = 19 * 60
            )
        )
    }

    @Test
    fun `pending resend selects only today slots other than current`() {
        val pending = listOf(
            payload("11:00"),
            payload("11:00", date = "2026-12-15"),
            payload("15:00")
        )
        val result = ReportRunPolicy.pendingToResend(pending, "2026-12-16", "15:00")
        assertEquals(1, result.size)
        assertEquals("11:00", result.first().slot)
    }
}
