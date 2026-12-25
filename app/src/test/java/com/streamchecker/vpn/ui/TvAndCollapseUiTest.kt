package com.streamchecker.vpn.ui

import com.streamchecker.vpn.model.LocationTestResult
import com.streamchecker.vpn.model.StreamCheckResult
import com.streamchecker.vpn.model.TestStatus
import com.streamchecker.vpn.model.VpnServer
import com.streamchecker.vpn.model.VpnVendor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvAndCollapseUiTest {

    private fun sampleServer(
        id: String,
        country: String,
        cc: String,
        city: String,
        region: String,
        lat: Double? = null,
        lon: Double? = null
    ) = VpnServer(
        vendor = VpnVendor.SURFSHARK,
        id = id,
        country = country,
        countryCode = cc,
        city = city,
        region = region,
        endpointHost = id,
        pubKey = "pubkey",
        latitude = lat,
        longitude = lon
    )

    @Test
    fun geoLookupPrefersExplicitCoordinatesAndFallsBackToCityAndCountry() {
        val explicit = sampleServer("s1", "Germany", "DE", "Frankfurt", "Europe", lat = 50.12, lon = 8.69)
        val pt1 = GeoLocationLookup.resolveCoordinates(explicit)
        assertEquals(50.12, pt1.latitude, 0.001)
        assertEquals(8.69, pt1.longitude, 0.001)

        val cityFallback = sampleServer("s2", "United States", "US", "Los Angeles", "Americas")
        val pt2 = GeoLocationLookup.resolveCoordinates(cityFallback)
        assertTrue(pt2.latitude in 33.0..35.0)
        assertTrue(pt2.longitude in -120.0..-117.0)

        val countryFallback = sampleServer("s3", "Japan", "JP", "UnknownTown", "Asia Pacific")
        val pt3 = GeoLocationLookup.resolveCoordinates(countryFallback)
        assertTrue(pt3.latitude in 30.0..45.0)
        assertTrue(pt3.longitude in 128.0..146.0)
    }

    @Test
    fun mapPinsClassifyQueuedTestingWorkingAndFailedStates() {
        val de = sampleServer("de-fra", "Germany", "DE", "Frankfurt", "Europe")
        val nl = sampleServer("nl-ams", "Netherlands", "NL", "Amsterdam", "Europe")
        val us = sampleServer("us-nyc", "United States", "US", "New York", "Americas")
        val jp = sampleServer("jp-tok", "Japan", "JP", "Tokyo", "Asia Pacific")

        val results = listOf(
            LocationTestResult(de.displayName(), de, TestStatus.PASS),
            LocationTestResult(nl.displayName(), nl, TestStatus.TESTING_STREAM),
            LocationTestResult(us.displayName(), us, TestStatus.PENDING),
            LocationTestResult(jp.displayName(), jp, TestStatus.FAIL)
        )

        val pins = GeoLocationLookup.buildPinsFromResults(results)
        assertEquals(4, pins.size)
        assertEquals(MapPinStatus.WORKING, pins.first { it.id == "de-fra" }.status)
        assertEquals(MapPinStatus.TESTING, pins.first { it.id == "nl-ams" }.status)
        assertEquals(MapPinStatus.QUEUED, pins.first { it.id == "us-nyc" }.status)
        assertEquals(MapPinStatus.FAILED, pins.first { it.id == "jp-tok" }.status)
    }

    @Test
    fun workingGraphBuildsSummaryEvenWithSingleWorkingLocation() {
        val de = sampleServer("de-fra", "Germany", "DE", "Frankfurt", "Europe")
        val check = StreamCheckResult(
            playlistOk = true,
            playlistHttpCode = 200,
            playlistLatencyMs = 150,
            channelsFound = 10,
            playlistError = null,
            streamOk = true,
            testedChannelName = "News HD",
            streamHttpCode = 200,
            streamContentType = "video/mp2t",
            streamTtfbMs = 210,
            streamBytesRead = 98_304,
            streamSpeedKbps = 4200,
            streamFormatDetected = "MPEG-TS",
            streamError = null
        )
        val results = listOf(LocationTestResult(de.displayName(), de, TestStatus.PASS, check = check))

        val graphSummary = WorkingComparisonHelper.buildForGraph(results, ComparisonSortMode.LOWEST_LATENCY)
        assertNotNull(graphSummary)
        assertEquals(1, graphSummary!!.rows.size)
        assertEquals(210L, graphSummary.lowestLatency.latencyMs)
        assertEquals(4200, graphSummary.highestSpeed.speedKbps)
    }

    @Test
    fun phoneSetupCollapseAutoCollapsesWhileRunningAndRestoresWhenStopped() {
        val controller = PhoneSetupCollapseController()

        // Initially idle -> setup fields visible, collapsed bar hidden
        val idle = controller.onRunnerStateChanged(isRunning = false)
        assertTrue(idle.showSetupFields)
        assertFalse(idle.showCollapsedBar)

        // Start running -> auto-collapse fields, show summary bar
        val running = controller.onRunnerStateChanged(isRunning = true)
        assertFalse(running.showSetupFields)
        assertTrue(running.showCollapsedBar)

        // User taps summary bar to peek at fields while running
        val peeked = controller.toggleWhileRunning(isRunning = true)
        assertTrue(peeked.showSetupFields)
        assertTrue(peeked.showCollapsedBar)

        // Subsequent snapshot updates while still running respect user's peek
        val stillRunning = controller.onRunnerStateChanged(isRunning = true)
        assertTrue(stillRunning.showSetupFields)
        assertTrue(stillRunning.showCollapsedBar)

        // Run finishes -> fields stay visible, collapsed bar hides
        val finished = controller.onRunnerStateChanged(isRunning = false)
        assertTrue(finished.showSetupFields)
        assertFalse(finished.showCollapsedBar)

        // Next run starts -> auto-collapses again cleanly
        val nextRun = controller.onRunnerStateChanged(isRunning = true)
        assertFalse(nextRun.showSetupFields)
        assertTrue(nextRun.showCollapsedBar)
    }

    @Test
    fun countryFlagAndCityFormattingUsesOnlyFlagAndCity() {
        val de = sampleServer("de-fra", "Germany", "DE", "Frankfurt", "Europe")
        assertEquals("🇩🇪 Frankfurt", GeoLocationLookup.formatFlagAndCity(de))

        val uk = sampleServer("uk-lon", "United Kingdom", "UK", "London", "Europe")
        assertEquals("🇬🇧 London", GeoLocationLookup.formatFlagAndCity(uk))

        val noCode = sampleServer("il-tlv", "Israel", "", "Tel Aviv", "Middle East and Africa")
        assertEquals("🇮🇱 Tel Aviv", GeoLocationLookup.formatFlagAndCity(noCode))
    }

    @Test
    fun tvCombinedCardPlannerNeverOverflowsAvailableHeight() {
        // Fits everything with zero hidden
        val fitAll = TvCombinedCardLayoutPlanner.computePlan(
            availableHeightPx = 300,
            workingCount = 3,
            otherCount = 4,
            workingRowHeightPx = 42,
            pillRowHeightPx = 30,
            footerHeightPx = 18,
            pillColumns = 2,
            hasActiveTestingInOther = true
        )
        assertEquals(3, fitAll.visibleWorkingCount)
        assertEquals(4, fitAll.visibleOtherCount)
        assertEquals(0, fitAll.totalHidden)

        // Tight budget with 10 working + 40 other -> must never exceed availableHeightPx and keeps 1 active testing row
        val tight = TvCombinedCardLayoutPlanner.computePlan(
            availableHeightPx = 220,
            workingCount = 10,
            otherCount = 40,
            workingRowHeightPx = 42,
            pillRowHeightPx = 30,
            footerHeightPx = 18,
            pillColumns = 2,
            hasActiveTestingInOther = true
        )
        assertTrue(tight.visibleWorkingCount > 0)
        assertTrue(tight.visibleOtherCount >= 2)
        assertTrue(tight.totalHidden > 0)
        val otherRows = (tight.visibleOtherCount + 1) / 2
        val totalHeight = tight.visibleWorkingCount * 42 + otherRows * 30 + 18
        assertTrue("Expected totalHeight=$totalHeight <= 220", totalHeight <= 220)
    }

    @Test
    fun tvLocationsNavigationStatusReflectsScrollBounds() {
        assertTrue(
            TvCombinedCardLayoutPlanner.formatNavigationStatus(0, 0, 0)
                .contains("Select a filter")
        )
        assertTrue(
            TvCombinedCardLayoutPlanner.formatNavigationStatus(0, 5, 6)
                .contains("Click any flag")
        )
        val topMoreBelow = TvCombinedCardLayoutPlanner.formatNavigationStatus(0, 7, 30)
        assertTrue(topMoreBelow.contains("1\u20138 of 30"))
        assertTrue(topMoreBelow.contains("\u25BC"))
        assertFalse(topMoreBelow.contains("\u25B2"))

        val middleBoth = TvCombinedCardLayoutPlanner.formatNavigationStatus(6, 13, 30)
        assertTrue(middleBoth.contains("7\u201314 of 30"))
        assertTrue(middleBoth.contains("\u25B2\u25BC"))

        val atBottom = TvCombinedCardLayoutPlanner.formatNavigationStatus(22, 29, 30)
        assertTrue(atBottom.contains("23\u201330 of 30"))
        assertTrue(atBottom.contains("\u25B2"))
        assertFalse(atBottom.contains("\u25BC"))
    }
}
