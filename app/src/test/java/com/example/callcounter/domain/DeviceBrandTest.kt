package com.example.callcounter.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceBrandTest {

    @Test
    fun `recognizes major domestic phone brands`() {
        assertEquals(DeviceBrand.XIAOMI, DeviceBrand.detect("Xiaomi", "Redmi"))
        assertEquals(DeviceBrand.XIAOMI, DeviceBrand.detect("Xiaomi", "POCO"))
        assertEquals(DeviceBrand.XIAOMI, DeviceBrand.detect("blackshark", null))
        assertEquals(DeviceBrand.HUAWEI, DeviceBrand.detect("HUAWEI", "HUAWEI"))
        assertEquals(DeviceBrand.HONOR, DeviceBrand.detect("HONOR", "HONOR"))
        assertEquals(DeviceBrand.HONOR, DeviceBrand.detect("Hihonor", "HONOR"))
        assertEquals(DeviceBrand.OPPO, DeviceBrand.detect("OPPO", "OPPO"))
        assertEquals(DeviceBrand.OPPO, DeviceBrand.detect("realme", "RMX"))
        assertEquals(DeviceBrand.OPPO, DeviceBrand.detect("OnePlus", "OnePlus"))
        assertEquals(DeviceBrand.VIVO, DeviceBrand.detect("vivo", "V2309A"))
        assertEquals(DeviceBrand.VIVO, DeviceBrand.detect("iQOO", "iQOO"))
        assertEquals(DeviceBrand.MEIZU, DeviceBrand.detect("Meizu", "mblu"))
        assertEquals(DeviceBrand.SAMSUNG, DeviceBrand.detect("samsung", "SM-S9180"))
    }

    @Test
    fun `unknown or empty brand falls back to generic`() {
        assertEquals(DeviceBrand.GENERIC, DeviceBrand.detect("Google", "Pixel"))
        assertEquals(DeviceBrand.GENERIC, DeviceBrand.detect("", ""))
        assertEquals(DeviceBrand.GENERIC, DeviceBrand.detect(null, null))
    }
}
