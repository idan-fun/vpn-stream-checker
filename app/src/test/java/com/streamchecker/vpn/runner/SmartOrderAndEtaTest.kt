package com.streamchecker.vpn.runner

import com.streamchecker.vpn.model.VpnServer
import com.streamchecker.vpn.model.VpnVendor
import com.streamchecker.vpn.ui.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmartOrderAndEtaTest {

    private fun srv(
        id: String,
        country: String,
        cc: String,
        city: String,
        load: Int,
        lat: Double,
        lon: Double
    ) = VpnServer(
        vendor = VpnVendor.SURFSHARK,
        id = id,
        country = country,
        countryCode = cc,
        city = city,
        endpointHost = "$id.prod.surfshark.com",
        pubKey = "PUB",
        load = load,
        latitude = lat,
        longitude = lon
    )

    @Test
    fun smartOrderPrioritizesLastWorkedThenNearbyLowLoadServers() {
        val australia = srv("au-syd", "Australia", "AU", "Sydney", load = 15, lat = -33.86, lon = 151.20)
        val usBusy = srv("us-nyc", "United States", "US", "New York", load = 88, lat = 40.71, lon = -74.00)
        val israelNear = srv("il-tlv", "Israel", "IL", "Tel Aviv", load = 20, lat = 32.08, lon = 34.78)
        val germanyLastWorkedBusy = srv("de-fra", "Germany", "DE", "Frankfurt", load = 55, lat = 50.11, lon = 8.68)
        val netherlandsLastWorked = srv("nl-ams", "Netherlands", "NL", "Amsterdam", load = 18, lat = 52.37, lon = 4.90)

        val input = listOf(australia, usBusy, israelNear, germanyLastWorkedBusy, netherlandsLastWorked)
        val userInTelAviv = GeoPoint(32.08, 34.78)

        // Disabled -> preserves original order verbatim
        val plain = SmartServerOrderer.orderServers(
            servers = input,
            lastWorkedIds = setOf("de-fra", "nl-ams"),
            smartOrderEnabled = false,
            userPoint = userInTelAviv
        )
        assertEquals(input.map { it.id }, plain.map { it.id })

        // Enabled -> Last Worked first (nl-ams lower load before de-fra), then nearby low-load (il-tlv) before far/busy
        val smart = SmartServerOrderer.orderServers(
            servers = input,
            lastWorkedIds = setOf("de-fra", "nl-ams"),
            smartOrderEnabled = true,
            userPoint = userInTelAviv
        )
        assertEquals("nl-ams", smart[0].id)
        assertEquals("de-fra", smart[1].id)
        assertEquals("il-tlv", smart[2].id)
        assertEquals("us-nyc", smart[4].id)
    }

    @Test
    fun etaTrackerTrimsOutlierAndFormatsReadableStrings() {
        val tracker = RunEtaTracker(windowSize = 10)
        assertNull(tracker.estimateRemainingMs(10))
        assertEquals("", RunEtaTracker.formatEtaShort(null))
        assertEquals("", RunEtaTracker.formatEtaShort(0L))

        // Record 4 normal 3s samples + 1 huge 25s timeout outlier
        repeat(4) { tracker.recordLocationDurationMs(3_000L) }
        tracker.recordLocationDurationMs(25_000L)

        // Single highest outlier is trimmed -> average stays 3,000 ms
        assertEquals(3_000L, tracker.averageDurationMs())
        assertEquals(30_000L, tracker.estimateRemainingMs(10))

        assertEquals("~45s left", RunEtaTracker.formatEtaShort(45_000L))
        assertEquals("~2m 10s left", RunEtaTracker.formatEtaShort(130_000L))
        assertEquals("~2m left", RunEtaTracker.formatEtaShort(120_000L))
        assertEquals("~1h 5m left", RunEtaTracker.formatEtaShort(3_900_000L))
    }
}
