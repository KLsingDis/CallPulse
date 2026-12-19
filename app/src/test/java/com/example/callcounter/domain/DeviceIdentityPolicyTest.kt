package com.example.callcounter.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceIdentityPolicyTest {

    @Test
    fun `normal android id is usable`() {
        assertTrue(DeviceIdentityPolicy.isUsable("a71f49a0b7fc07bd"))
        assertTrue(DeviceIdentityPolicy.isUsable(" 1234567890abcdef "))
    }

    @Test
    fun `blank short and all zero ids are rejected`() {
        assertFalse(DeviceIdentityPolicy.isUsable(null))
        assertFalse(DeviceIdentityPolicy.isUsable(""))
        assertFalse(DeviceIdentityPolicy.isUsable("   "))
        assertFalse(DeviceIdentityPolicy.isUsable("abc"))
        assertFalse(DeviceIdentityPolicy.isUsable("0000000000000000"))
        assertFalse(DeviceIdentityPolicy.isUsable("0".repeat(64)))
        assertFalse(DeviceIdentityPolicy.isUsable("x".repeat(65)))
    }
}
