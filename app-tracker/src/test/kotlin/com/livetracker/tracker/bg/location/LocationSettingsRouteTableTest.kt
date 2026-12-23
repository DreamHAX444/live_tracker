package com.livetracker.tracker.bg.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationSettingsRouteTableTest {
    @Test
    fun resolvesPixelSamsungXiaomiInfinixAcrossAndroid14To17() {
        val pixel = LocationSettingsRouteTable.resolveRoute("Google", "google", "Pixel 6 Pro", 36)
        assertEquals(OemFamily.PIXEL_STOCK, pixel.oem)
        assertEquals("Android 16", pixel.sdkRangeLabel)
        assertTrue(pixel.toggleViewIds.isNotEmpty())
        assertTrue(pixel.toggleTextHints.contains("Use location"))

        val samsung = LocationSettingsRouteTable.resolveRoute("samsung", "samsung", "SM-A155F", 35)
        assertEquals(OemFamily.SAMSUNG_ONE_UI, samsung.oem)
        assertEquals("Android 15", samsung.sdkRangeLabel)

        val redmi = LocationSettingsRouteTable.resolveRoute("Xiaomi", "Redmi", "2201117TY", 34)
        assertEquals(OemFamily.XIAOMI_HYPER_OS, redmi.oem)
        assertEquals("Android 14", redmi.sdkRangeLabel)

        val infinix = LocationSettingsRouteTable.resolveRoute("INFINIX", "Infinix", "X6532", 37)
        assertEquals(OemFamily.INFINIX_XOS, infinix.oem)
        assertEquals("Android 17+", infinix.sdkRangeLabel)

        val other = LocationSettingsRouteTable.resolveRoute("UnknownOEM", "other", "Phone X", 36)
        assertEquals(OemFamily.GENERIC_ANDROID, other.oem)
        assertTrue(other.toggleTextHints.isNotEmpty())
    }
}
