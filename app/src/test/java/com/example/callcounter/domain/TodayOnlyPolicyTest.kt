package com.example.callcounter.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TodayOnlyPolicyTest {

    @Test
    fun `only today's date is uploadable`() {
        assertTrue(TodayOnlyPolicy.isUploadable("2026-12-15", "2026-12-15"))
        assertFalse(TodayOnlyPolicy.isUploadable("2026-12-14", "2026-12-15"))
        assertFalse(TodayOnlyPolicy.isUploadable("2026-12-16", "2026-12-15"))
    }

    @Test
    fun `latest missing slot only considers passed slots`() {
        val slots = ReportSlots.parse("11:00,15:00,18:00")
        val at14 = 14 * 60
        assertEquals(
            "11:00",
            TodayOnlyPolicy.latestMissingSlot(slots, at14, emptySet())
        )
        assertNull(
            TodayOnlyPolicy.latestMissingSlot(slots, at14, setOf("11:00"))
        )
    }

    @Test
    fun `latest missing slot stops when all passed slots done`() {
        val slots = ReportSlots.parse("11:00,15:00,18:00")
        val at16 = 16 * 60
        assertEquals(
            "15:00",
            TodayOnlyPolicy.latestMissingSlot(slots, at16, setOf("11:00"))
        )
        assertNull(
            TodayOnlyPolicy.latestMissingSlot(slots, at16, setOf("11:00", "15:00"))
        )
    }

    @Test
    fun `latest missing slot never backfills older slot when latest elapsed is done`() {
        val slots = ReportSlots.parse("11:00,15:00,18:00")
        assertNull(
            TodayOnlyPolicy.latestMissingSlot(slots, 16 * 60, setOf("15:00"))
        )
    }

    @Test
    fun `default slots are 11 15 18`() {
        assertEquals(
            listOf("11:00", "15:00", "18:00"),
            ReportSlots.parse(ReportSlots.DEFAULT_SLOTS).map { it.label }
        )
    }

    @Test
    fun `manual report uses latest elapsed slot`() {
        val slots = ReportSlots.parse("11:00,15:00,18:00")
        assertEquals(
            "11:00",
            TodayOnlyPolicy.slotForManualReport(slots, 12 * 60)?.label
        )
        assertEquals(
            "15:00",
            TodayOnlyPolicy.slotForManualReport(slots, 16 * 60)?.label
        )
        assertEquals(
            "18:00",
            TodayOnlyPolicy.slotForManualReport(slots, 20 * 60)?.label
        )
    }

    @Test
    fun `manual report before first slot has no due slot`() {
        val slots = ReportSlots.parse("11:00,15:00,18:00")
        assertNull(TodayOnlyPolicy.slotForManualReport(slots, 9 * 60))
        assertNull(TodayOnlyPolicy.slotForManualReport(emptyList(), 9 * 60))
    }
}
