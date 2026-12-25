package com.streamchecker.vpn.ui

import com.streamchecker.vpn.model.LocationTestResult
import com.streamchecker.vpn.model.StreamCheckResult
import com.streamchecker.vpn.model.TestStatus
import com.streamchecker.vpn.model.VpnServer
import com.streamchecker.vpn.model.VpnVendor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkingComparisonHelperTest {

    private fun makeResult(
        id: String,
        country: String,
        city: String,
        status: TestStatus,
        ttfbMs: Long,
        speedKbps: Int
    ): LocationTestResult {
        val server = VpnServer(
            vendor = VpnVendor.SURFSHARK,
            id = id,
            country = country,
            countryCode = id.take(2).uppercase(),
            city = city,
            region = "Europe",
            endpointHost = "$id.prod.surfshark.com",
            pubKey = "PUB"
        )
        val check = StreamCheckResult(
            playlistOk = status == TestStatus.PASS,
            playlistHttpCode = 200,
            playlistLatencyMs = ttfbMs,
            channelsFound = 10,
            playlistError = null,
            streamOk = status == TestStatus.PASS,
            testedChannelName = "Sports HD",
            streamHttpCode = 200,
            streamContentType = "video/mp2t",
            streamTtfbMs = ttfbMs,
            streamBytesRead = 98_304,
            streamSpeedKbps = speedKbps,
            streamFormatDetected = "MPEG-TS",
            streamError = null
        )
        return LocationTestResult(
            location = server.displayName(),
            server = server,
            status = status,
            check = check
        )
    }

    @Test
    fun hiddenWhenStopOnFirstWorkingIsEnabledOrFewerThanTwoPass() {
        val twoWorking = listOf(
            makeResult("de-fra", "Germany", "Frankfurt", TestStatus.PASS, 150L, 3500),
            makeResult("nl-ams", "Netherlands", "Amsterdam", TestStatus.PASS, 220L, 4800)
        )
        assertNull(WorkingComparisonHelper.build(twoWorking, stopOnFirstWorking = true))

        val oneWorking = listOf(
            makeResult("de-fra", "Germany", "Frankfurt", TestStatus.PASS, 150L, 3500),
            makeResult("us-nyc", "United States", "New York", TestStatus.FAIL, 0L, 0)
        )
        assertNull(WorkingComparisonHelper.build(oneWorking, stopOnFirstWorking = false))
    }

    @Test
    fun comparesLatencyAndSpeedAcrossWorkingLocationsAndSupportsSorting() {
        val results = listOf(
            makeResult("uk-lon", "United Kingdom", "London", TestStatus.PASS, 400L, 2400),
            makeResult("de-fra", "Germany", "Frankfurt", TestStatus.PASS, 150L, 3200),
            makeResult("nl-ams", "Netherlands", "Amsterdam", TestStatus.PASS, 220L, 4800),
            makeResult("fr-par", "France", "Paris", TestStatus.FAIL, 0L, 0)
        )

        val byLatency = WorkingComparisonHelper.build(
            results = results,
            stopOnFirstWorking = false,
            sortMode = ComparisonSortMode.LOWEST_LATENCY
        )
        assertNotNull(byLatency)
        byLatency!!

        assertEquals(3, byLatency.rows.size)
        assertEquals("Germany — Frankfurt", byLatency.lowestLatency.location)
        assertEquals("Netherlands — Amsterdam", byLatency.highestSpeed.location)

        // Sorted by lowest latency first
        assertEquals(listOf("Germany — Frankfurt", "Netherlands — Amsterdam", "United Kingdom — London"), byLatency.rows.map { it.location })
        assertEquals(0L, byLatency.rows[0].latencyDeltaMs)
        assertEquals(100, byLatency.rows[0].latencyScorePercent)
        assertTrue(byLatency.rows[0].isLowestLatency)
        assertFalse(byLatency.rows[0].isHighestSpeed)

        assertEquals(70L, byLatency.rows[1].latencyDeltaMs)
        assertEquals(100, byLatency.rows[1].speedPercentOfMax)
        assertTrue(byLatency.rows[1].isHighestSpeed)

        assertEquals(50, byLatency.rows[2].speedPercentOfMax) // 2400 / 4800 = 50%

        // Sorted by highest speed first
        val bySpeed = WorkingComparisonHelper.build(
            results = results,
            stopOnFirstWorking = false,
            sortMode = ComparisonSortMode.HIGHEST_SPEED
        )!!
        assertEquals(
            listOf("Netherlands — Amsterdam", "Germany — Frankfurt", "United Kingdom — London"),
            bySpeed.rows.map { it.location }
        )

        val report = WorkingComparisonHelper.formatTextReport(bySpeed)
        assertTrue(report.contains("Lowest Latency: Germany — Frankfurt (150ms)"))
        assertTrue(report.contains("Highest Speed:  Netherlands — Amsterdam (4800 kbps)"))
    }
}
