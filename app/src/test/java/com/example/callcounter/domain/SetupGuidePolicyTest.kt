package com.example.callcounter.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupGuidePolicyTest {

    @Test
    fun `fresh install always shows full guide`() {
        val mode = SetupGuidePolicy.modeFor(
            SetupState(0, 8, bound = false, hasCallLogPermission = false, scheduled = false)
        )
        assertEquals(SetupGuideMode.FULL_GUIDE, mode)
    }

    @Test
    fun `update with complete setup shows summary only`() {
        val mode = SetupGuidePolicy.modeFor(
            SetupState(7, 8, bound = true, hasCallLogPermission = true, scheduled = true)
        )
        assertEquals(SetupGuideMode.UPDATE_SUMMARY, mode)
    }

    @Test
    fun `update missing binding or permission needs action`() {
        val missingBinding = SetupGuidePolicy.modeFor(
            SetupState(7, 8, bound = false, hasCallLogPermission = true, scheduled = false)
        )
        val missingPermission = SetupGuidePolicy.modeFor(
            SetupState(7, 8, bound = true, hasCallLogPermission = false, scheduled = true)
        )
        val missingSchedule = SetupGuidePolicy.modeFor(
            SetupState(7, 8, bound = true, hasCallLogPermission = true, scheduled = false)
        )
        assertEquals(SetupGuideMode.UPDATE_NEEDS_ACTION, missingBinding)
        assertEquals(SetupGuideMode.UPDATE_NEEDS_ACTION, missingPermission)
        assertEquals(SetupGuideMode.UPDATE_NEEDS_ACTION, missingSchedule)
    }

    @Test
    fun `same version does not repeat guide`() {
        val mode = SetupGuidePolicy.modeFor(
            SetupState(8, 8, bound = true, hasCallLogPermission = true, scheduled = true)
        )
        assertEquals(SetupGuideMode.NONE, mode)
    }

    @Test
    fun `phone number normalization and validation`() {
        assertTrue(PhoneNumber.isValid("13800138000"))
        assertTrue(PhoneNumber.isValid(" 138-0013-8000 "))
        assertFalse(PhoneNumber.isValid("1380013800"))
        assertFalse(PhoneNumber.isValid("abc"))
        assertEquals("13800138000", PhoneNumber.normalize(" 138-0013-8000 "))
    }
}
