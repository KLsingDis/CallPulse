package com.example.callcounter.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkInstallPolicyTest {

    private val validHash = "f80ac247310ebda75143b60e8d66f51dfbe8229b2e93d38feae2030afaf6806f"

    @Test
    fun `validates sha256 hex format`() {
        assertTrue(ApkInstallPolicy.isValidSha256(validHash))
        assertTrue(ApkInstallPolicy.isValidSha256(validHash.uppercase()))
        assertFalse(ApkInstallPolicy.isValidSha256("abc123"))
        assertFalse(ApkInstallPolicy.isValidSha256("z".repeat(64)))
    }

    @Test
    fun `matches sha256 case insensitively and allows empty expected`() {
        assertTrue(ApkInstallPolicy.matchesSha256(validHash, ""))
        assertTrue(ApkInstallPolicy.matchesSha256(validHash, validHash.uppercase()))
        assertFalse(ApkInstallPolicy.matchesSha256(validHash, "0".repeat(64)))
        assertFalse(ApkInstallPolicy.matchesSha256(validHash, "bad-hash"))
    }
}
