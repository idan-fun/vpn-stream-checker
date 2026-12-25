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

    @Test
    fun comparesAndSortsByServerLoadAndHandlesCustomWithoutLoad() {
        fun makeWithLoad(id: String, country: String, city: String, load: Int, ttfb: Long, spd: Int, vendor: VpnVendor = VpnVendor.SURFSHARK): LocationTestResult {
            val base = makeResult(id, country, city, TestStatus.PASS, ttfb, spd)
            return base.copy(server = base.server!!.copy(load = load, vendor = vendor))
        }

        val results = listOf(
            makeWithLoad("de-fra", "Germany", "Frankfurt", load = 68, ttfb = 150L, spd = 3200),
            makeWithLoad("nl-ams", "Netherlands", "Amsterdam", load = 18, ttfb = 210L, spd = 4500),
            makeWithLoad("us-nyc", "United States", "New York", load = 42, ttfb = 310L, spd = 2900),
            makeWithLoad("custom-1", "Custom", "Home", load = 0, ttfb = 180L, spd = 3000, vendor = VpnVendor.CUSTOM)
        )

        val byLoad = WorkingComparisonHelper.build(
            results = results,
            stopOnFirstWorking = false,
            sortMode = ComparisonSortMode.LOWEST_LOAD
        )!!

        assertEquals(
            listOf("Netherlands — Amsterdam", "United States — New York", "Germany — Frankfurt", "Custom — Home"),
            byLoad.rows.map { it.location }
        )
        assertEquals(18, byLoad.lowestLoad?.serverLoadPercent)
        assertTrue(byLoad.rows[0].isLowestLoad)
        assertEquals("18% (Best)", WorkingComparisonHelper.formatLoadLabel(byLoad.rows[0]))
        assertEquals("42%", WorkingComparisonHelper.formatLoadLabel(byLoad.rows[1]))
        assertEquals(null, byLoad.rows[3].serverLoadPercent)
        assertEquals("N/A", WorkingComparisonHelper.formatLoadLabel(byLoad.rows[3]))

        val report = WorkingComparisonHelper.formatTextReport(byLoad)
        assertTrue(report.contains("Lowest Load:    Netherlands — Amsterdam (18%)"))
        assertTrue(report.contains("| Load 18%"))
    }

    @Test
    fun classifiesQualityTiersAndRanksByBestOverallCompositeScore() {
        assertEquals(StreamQualityTier.UHD_4K, WorkingComparisonHelper.classifyQualityTier(18_000))
        assertEquals(StreamQualityTier.FHD_1080P, WorkingComparisonHelper.classifyQualityTier(7_500))
        assertEquals(StreamQualityTier.HD_720P, WorkingComparisonHelper.classifyQualityTier(3_200))
        assertEquals(StreamQualityTier.SD, WorkingComparisonHelper.classifyQualityTier(900))
        assertEquals(StreamQualityTier.UNKNOWN, WorkingComparisonHelper.classifyQualityTier(0))

        fun makeFull(id: String, country: String, city: String, load: Int, ttfb: Long, spd: Int): LocationTestResult {
            val base = makeResult(id, country, city, TestStatus.PASS, ttfb, spd)
            return base.copy(server = base.server!!.copy(load = load))
        }

        // Balanced fast+low-latency+low-load server should beat slow-latency or heavily loaded extremes
        val results = listOf(
            makeFull("us-nyc", "United States", "New York", load = 92, ttfb = 900L, spd = 16_000),
            makeFull("de-fra", "Germany", "Frankfurt", load = 15, ttfb = 140L, spd = 14_500),
            makeFull("uk-lon", "United Kingdom", "London", load = 50, ttfb = 130L, spd = 1_200)
        )

        val summary = WorkingComparisonHelper.build(
            results = results,
            stopOnFirstWorking = false,
            sortMode = ComparisonSortMode.BEST_OVERALL
        )!!

        assertEquals("Germany — Frankfurt", summary.bestOverall.location)
        assertEquals("Germany — Frankfurt", summary.rows[0].location)
        assertTrue(summary.rows[0].isBestOverall)
        assertEquals(StreamQualityTier.FHD_1080P, summary.rows[0].qualityTier)
        assertEquals(StreamQualityTier.UHD_4K, summary.rows.first { it.location.contains("New York") }.qualityTier)
        assertEquals(StreamQualityTier.SD, summary.rows.first { it.location.contains("London") }.qualityTier)

        val report = WorkingComparisonHelper.formatTextReport(summary)
        assertTrue(report.contains("Best Overall:   Germany — Frankfurt"))
        assertTrue(report.contains("[FHD]"))
    }
}
