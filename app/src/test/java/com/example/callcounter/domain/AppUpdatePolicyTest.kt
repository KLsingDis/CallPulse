package com.example.callcounter.domain

import com.example.callcounter.data.model.AppUpdateInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdatePolicyTest {

    private val sampleUpdate = AppUpdateInfo(
        latestVersion = "2.2.0",
        latestVersionCode = 18,
        minVersion = "2.1.0",
        minVersionCode = 15,
        downloadUrl = "https://gitee.com/klsing/call-pulse/releases/download/v2.2.0/app.apk",
        releaseNotes = "修复全天统计口径"
    )

    @Test
    fun `returns none when info is null or url is unsafe`() {
        assertEquals(
            AppUpdateAction.NONE,
            AppUpdatePolicy.evaluate(17, null, 0, "", "2026-12-23")
        )
        val httpUpdate = sampleUpdate.copy(downloadUrl = "http://example.com/app.apk")
        assertEquals(
            AppUpdateAction.NONE,
            AppUpdatePolicy.evaluate(10, httpUpdate, 0, "", "2026-12-23")
        )
        assertFalse(AppUpdatePolicy.hasAvailableUpdate(10, httpUpdate))
    }

    @Test
    fun `returns optional when newer version available and not dismissed today`() {
        assertEquals(
            AppUpdateAction.OPTIONAL,
            AppUpdatePolicy.evaluate(17, sampleUpdate, 0, "", "2026-12-23")
        )
        assertEquals(
            AppUpdateAction.NONE,
            AppUpdatePolicy.evaluate(17, sampleUpdate, 18, "2026-12-23", "2026-12-23")
        )
        assertEquals(
            AppUpdateAction.OPTIONAL,
            AppUpdatePolicy.evaluate(17, sampleUpdate, 18, "2026-12-22", "2026-12-23")
        )
        assertTrue(AppUpdatePolicy.hasAvailableUpdate(17, sampleUpdate))
    }

    @Test
    fun `returns force when below min version even if dismissed today`() {
        assertEquals(
            AppUpdateAction.FORCE,
            AppUpdatePolicy.evaluate(14, sampleUpdate, 18, "2026-12-23", "2026-12-23")
        )
    }

    @Test
    fun `returns none when current version is up to date`() {
        assertEquals(
            AppUpdateAction.NONE,
            AppUpdatePolicy.evaluate(18, sampleUpdate, 0, "", "2026-12-23")
        )
        assertFalse(AppUpdatePolicy.hasAvailableUpdate(18, sampleUpdate))
    }
}
