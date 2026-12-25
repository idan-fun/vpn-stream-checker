package com.streamchecker.vpn.runner

import com.streamchecker.vpn.model.LocationTestResult
import com.streamchecker.vpn.model.TestStatus
import com.streamchecker.vpn.model.VpnServer
import com.streamchecker.vpn.model.VpnVendor
import org.junit.Assert.assertEquals
import org.junit.Test

class LastWorkedTrackerTest {

    private fun server(id: String) = VpnServer(
        vendor = VpnVendor.SURFSHARK,
        id = id,
        country = "Country",
        countryCode = "CC",
        city = id,
        endpointHost = "$id.example.com",
        pubKey = "KEY"
    )

    @Test
    fun applySingleResultAddsPassingRemovesFailingAndIgnoresInProgress() {
        var ids = setOf("de-fra", "nl-ams")

        // New passing server gets added
        ids = LastWorkedTracker.applySingleResult(ids, "uk-lon", TestStatus.PASS)
        assertEquals(setOf("de-fra", "nl-ams", "uk-lon"), ids)

        // Previously working server that now fails gets removed
        ids = LastWorkedTracker.applySingleResult(ids, "nl-ams", TestStatus.FAIL)
        assertEquals(setOf("de-fra", "uk-lon"), ids)

        // VPN error also removes it
        ids = LastWorkedTracker.applySingleResult(ids, "uk-lon", TestStatus.VPN_ERROR)
        assertEquals(setOf("de-fra"), ids)

        // Pending/Testing/Skipped do not modify existing set
        assertEquals(ids, LastWorkedTracker.applySingleResult(ids, "de-fra", TestStatus.PENDING))
        assertEquals(ids, LastWorkedTracker.applySingleResult(ids, "de-fra", TestStatus.TESTING_STREAM))
        assertEquals(ids, LastWorkedTracker.applySingleResult(ids, "de-fra", TestStatus.SKIPPED))
    }

    @Test
    fun mergeRunResultsUpdatesOnlyTestedServers() {
        val previous = setOf("de-fra", "us-nyc", "nl-ams")
        val results = listOf(
            LocationTestResult("de-fra", server("de-fra"), TestStatus.PASS),
            LocationTestResult("nl-ams", server("nl-ams"), TestStatus.PLAYLIST_ONLY_OK),
            LocationTestResult("il-tlv", server("il-tlv"), TestStatus.PASS),
            LocationTestResult("us-nyc", server("us-nyc"), TestStatus.PENDING)
        )

        val merged = LastWorkedTracker.mergeRunResults(previous, results)
        // de-fra stayed PASS, il-tlv added, nl-ams failed & removed, us-nyc was untested (PENDING) so kept
        assertEquals(setOf("de-fra", "us-nyc", "il-tlv"), merged)
    }
}
