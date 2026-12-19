package com.example.callcounter.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScopeVolumePolicyTest {

    @Test
    fun `only store manager and supervisor show scope card`() {
        assertEquals(ScopeCardKind.STORE, ScopeVolumePolicy.cardKind("operations"))
        assertEquals(ScopeCardKind.TEAM, ScopeVolumePolicy.cardKind("supervisor"))
        assertEquals(ScopeCardKind.NONE, ScopeVolumePolicy.cardKind("sales"))
        assertEquals(ScopeCardKind.NONE, ScopeVolumePolicy.cardKind("admin"))
        assertEquals(ScopeCardKind.NONE, ScopeVolumePolicy.cardKind("ops_staff"))
        assertEquals(ScopeCardKind.NONE, ScopeVolumePolicy.cardKind(""))
        assertEquals(ScopeCardKind.NONE, ScopeVolumePolicy.cardKind(null))
    }

    @Test
    fun `notice codes map to known notices`() {
        assertEquals(ScopeNotice.NO_STORE, ScopeVolumePolicy.noticeOf("NO_STORE"))
        assertEquals(ScopeNotice.NO_TEAM_MEMBERS, ScopeVolumePolicy.noticeOf("NO_TEAM_MEMBERS"))
        assertEquals(ScopeNotice.NONE, ScopeVolumePolicy.noticeOf(""))
        assertEquals(ScopeNotice.NONE, ScopeVolumePolicy.noticeOf("SOMETHING_ELSE"))
    }

    @Test
    fun `no store degrade only applies to store manager with non store scope`() {
        assertTrue(ScopeVolumePolicy.isNoStoreDegrade("operations", "self"))
        assertFalse(ScopeVolumePolicy.isNoStoreDegrade("operations", "store"))
        assertFalse(ScopeVolumePolicy.isNoStoreDegrade("supervisor", "team"))
        assertFalse(ScopeVolumePolicy.isNoStoreDegrade("sales", "self"))
    }

    @Test
    fun `name preview trims blank names and caps count`() {
        assertEquals("吴桐、孙悦、高远", ScopeVolumePolicy.namePreview(listOf(" 吴桐 ", "孙悦", "", "高远")))
        assertEquals("吴桐、孙悦", ScopeVolumePolicy.namePreview(listOf("吴桐", "孙悦", "高远"), max = 2))
        assertEquals("", ScopeVolumePolicy.namePreview(listOf(" ", "")))
        assertEquals("", ScopeVolumePolicy.namePreview(listOf("吴桐"), max = 0))
    }
}
