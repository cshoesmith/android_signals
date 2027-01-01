package com.example.androidsignals

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalModelsTest {

    @Test
    fun `determineSignalQuality grades wifi boundaries accurately`() {
        assertEquals(SignalQuality.EXCELLENT, determineSignalQuality(SignalType.WIFI, -55, true))
        assertEquals(SignalQuality.GOOD, determineSignalQuality(SignalType.WIFI, -56, true))
        assertEquals(SignalQuality.GOOD, determineSignalQuality(SignalType.WIFI, -67, true))
        assertEquals(SignalQuality.BAD, determineSignalQuality(SignalType.WIFI, -68, true))
        assertEquals(SignalQuality.BAD, determineSignalQuality(SignalType.WIFI, -75, true))
        assertEquals(SignalQuality.TERRIBLE, determineSignalQuality(SignalType.WIFI, -76, true))
    }

    @Test
    fun `determineSignalQuality grades cellular and satellite boundaries`() {
        assertEquals(SignalQuality.EXCELLENT, determineSignalQuality(SignalType.CELLULAR, -85, true))
        assertEquals(SignalQuality.GOOD, determineSignalQuality(SignalType.CELLULAR, -95, true))
        assertEquals(SignalQuality.BAD, determineSignalQuality(SignalType.CELLULAR, -105, true))
        assertEquals(SignalQuality.TERRIBLE, determineSignalQuality(SignalType.CELLULAR, -110, true))

        assertEquals(SignalQuality.EXCELLENT, determineSignalQuality(SignalType.SATELLITE, -95, true))
        assertEquals(SignalQuality.GOOD, determineSignalQuality(SignalType.SATELLITE, -105, true))
        assertEquals(SignalQuality.BAD, determineSignalQuality(SignalType.SATELLITE, -115, true))
        assertEquals(SignalQuality.TERRIBLE, determineSignalQuality(SignalType.SATELLITE, -120, true))
    }

    @Test
    fun `determineSignalQuality returns NONE when disconnected or null`() {
        assertEquals(SignalQuality.NONE, determineSignalQuality(SignalType.WIFI, -45, false))
        assertEquals(SignalQuality.NONE, determineSignalQuality(SignalType.CELLULAR, null, true))
        assertEquals(SignalQuality.NONE, determineSignalQuality(SignalType.SATELLITE, null, false))
    }

    @Test
    fun `sanitizeSsid strips quotes and filters unknown placeholders`() {
        assertEquals("Home_5G", sanitizeSsid("\"Home_5G\""))
        assertEquals("Office WiFi", sanitizeSsid("  Office WiFi  "))
        assertNull(sanitizeSsid("<unknown ssid>"))
        assertNull(sanitizeSsid("\"<unknown ssid>\""))
        assertNull(sanitizeSsid("0x"))
        assertNull(sanitizeSsid(""))
        assertNull(sanitizeSsid(null))
    }

    @Test
    fun `toGridKey quantizes nearby coordinates into same cell`() {
        val a = toGridKey(-33.86881, 151.20931)
        val b = toGridKey(-33.86889, 151.20939)
        val c = toGridKey(-33.86900, 151.20931)
        assertEquals(a, b)
        assertTrue(a != c)
    }

    @Test
    fun `mergeTrackedPoint deduplicates identical values and preserves unaffected radios`() {
        val existing = TrackedPoint(
            latitude = -33.8688,
            longitude = 151.2093,
            wifiStrength = -60,
            cellStrength = -90,
            satelliteStrength = null,
            wifiNetwork = "CafeNet",
            cellNetwork = "Telstra",
            timestampMillis = 1000L
        )

        // Identical incoming reading produces null (no-op)
        val duplicate = existing.copy(timestampMillis = 2000L)
        assertNull(mergeTrackedPoint(existing, duplicate))

        // Walking past with Wi-Fi disconnected preserves prior Wi-Fi mapping while updating cell
        val cellOnlyUpdate = TrackedPoint(
            latitude = -33.86882,
            longitude = 151.20932,
            wifiStrength = null,
            cellStrength = -82,
            satelliteStrength = null,
            wifiNetwork = null,
            cellNetwork = "Telstra",
            timestampMillis = 3000L
        )
        val merged = mergeTrackedPoint(existing, cellOnlyUpdate)
        assertNotNull(merged)
        assertEquals(-60, merged!!.wifiStrength)
        assertEquals("CafeNet", merged.wifiNetwork)
        assertEquals(-82, merged.cellStrength)
        assertEquals(3000L, merged.timestampMillis)
    }

    @Test
    fun `exportTrackedPointsToCsv escapes commas and quotes properly`() {
        val points = listOf(
            TrackedPoint(
                latitude = -33.8688,
                longitude = 151.2093,
                wifiStrength = -52,
                cellStrength = -88,
                satelliteStrength = null,
                wifiNetwork = "Joe's \"Fast\", WiFi",
                cellNetwork = "Optus",
                timestampMillis = 1700000000000L
            )
        )
        val csv = exportTrackedPointsToCsv(points)
        val lines = csv.trim().lines()
        assertEquals(2, lines.size)
        assertEquals(
            "timestamp_ms,latitude,longitude,wifi_dbm,wifi_network,cell_dbm,cell_network,satellite_dbm",
            lines[0]
        )
        assertTrue(lines[1].contains("\"Joe's \"\"Fast\"\", WiFi\""))
        assertTrue(lines[1].endsWith(",Optus,"))
    }

    @Test
    fun `exportTrackedPointsToGeoJson emits valid FeatureCollection with lon lat order`() {
        val points = listOf(
            TrackedPoint(
                latitude = -33.8688,
                longitude = 151.2093,
                wifiStrength = -58,
                cellStrength = -91,
                satelliteStrength = -102,
                wifiNetwork = "My \"Net\"",
                cellNetwork = "Telstra",
                timestampMillis = 1700000000000L
            )
        )
        val geoJson = exportTrackedPointsToGeoJson(points)
        assertTrue(geoJson.contains("\"type\": \"FeatureCollection\""))
        assertTrue(geoJson.contains("\"coordinates\": [151.2093, -33.8688]"))
        assertTrue(geoJson.contains("\"wifi_network\": \"My \\\"Net\\\"\""))
        assertTrue(geoJson.contains("\"satellite_dbm\": -102"))
    }
}
