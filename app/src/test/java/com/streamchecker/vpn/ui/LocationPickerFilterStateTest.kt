package com.streamchecker.vpn.ui

import com.streamchecker.vpn.model.VpnServer
import com.streamchecker.vpn.model.VpnVendor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationPickerFilterStateTest {

    private val servers = listOf(
        VpnServer(VpnVendor.SURFSHARK, "de-ber", "Germany", "DE", "Berlin", "Europe", "de-ber.prod.surfshark.com", 51820, "K1", 20),
        VpnServer(VpnVendor.SURFSHARK, "de-fra", "Germany", "DE", "Frankfurt", "Europe", "de-fra.prod.surfshark.com", 51820, "K2", 10),
        VpnServer(VpnVendor.SURFSHARK, "nl-ams", "Netherlands", "NL", "Amsterdam", "Europe", "nl-ams.prod.surfshark.com", 51820, "K3", 15),
        VpnServer(VpnVendor.SURFSHARK, "us-nyc", "United States", "US", "New York", "Americas", "us-nyc.prod.surfshark.com", 51820, "K4", 25),
        VpnServer(VpnVendor.SURFSHARK, "il-tlv", "Israel", "IL", "Tel Aviv", "Middle East and Africa", "il-tlv.prod.surfshark.com", 51820, "K5", 12)
    )

    @Test
    fun selectingRegionShowsOnlyThatRegionsLocationsAndSelectsThem() {
        val selected = servers.map { it.id }.toMutableSet()
        val state = LocationPickerFilterState(servers, selected)

        val visibleEurope = state.setRegion(LocationRegionFilter.EUROPE, replaceSelectionWithMatches = true)
        assertEquals(3, visibleEurope.size)
        assertTrue(visibleEurope.all { it.region == "Europe" })
        assertEquals(setOf("de-ber", "de-fra", "nl-ams"), state.selectedIds)

        val visibleAmericas = state.setRegion(LocationRegionFilter.AMERICAS, replaceSelectionWithMatches = true)
        assertEquals(1, visibleAmericas.size)
        assertEquals("us-nyc", visibleAmericas[0].id)
        assertEquals(setOf("us-nyc"), state.selectedIds)
    }

    @Test
    fun searchThenOnlyShownSelectsOnlySearchMatchesAndAddShownCombines() {
        // Start with ALL 5 servers selected (the default state)
        val selected = servers.map { it.id }.toMutableSet()
        val state = LocationPickerFilterState(servers, selected)

        // Search "Germany" and tap "Only Shown" -> ONLY Germany cities selected!
        val germanyMatches = state.setSearch("Germany")
        assertEquals(2, germanyMatches.size)
        state.selectOnlyVisible()
        assertEquals(setOf("de-ber", "de-fra"), state.selectedIds)

        // Now search "Israel" and tap "+ Shown" -> Germany + Israel selected!
        val israelMatches = state.setSearch("Israel")
        assertEquals(1, israelMatches.size)
        state.addVisibleToSelection()
        assertEquals(setOf("de-ber", "de-fra", "il-tlv"), state.selectedIds)

        // Clear All clears everything even while a search filter is active
        state.clearAllSelection()
        assertTrue(state.selectedIds.isEmpty())
    }

    @Test
    fun onePerCountryFilterShowsLowestLoadCityPerCountry() {
        val selected = servers.map { it.id }.toMutableSet()
        val state = LocationPickerFilterState(servers, selected)

        val visible = state.setRegion(LocationRegionFilter.ONE_PER_COUNTRY, replaceSelectionWithMatches = true)
        assertEquals(4, visible.size)
        assertTrue(visible.any { it.id == "de-fra" }) // load 10 < 20
        assertTrue(visible.none { it.id == "de-ber" })
        assertEquals(setOf("de-fra", "nl-ams", "us-nyc", "il-tlv"), state.selectedIds)
    }

    @Test
    fun lastWorkedCategoryShowsAndSelectsOnlyPreviouslyWorkingLocations() {
        val selected = servers.map { it.id }.toMutableSet()
        val state = LocationPickerFilterState(
            allServers = servers,
            selectedIds = selected,
            lastWorkedIds = setOf("de-fra", "il-tlv", "removed-server-id")
        )

        assertEquals(2, state.lastWorkedMatchCount())
        val visible = state.setRegion(LocationRegionFilter.LAST_WORKED, replaceSelectionWithMatches = true)
        assertEquals(listOf("de-fra", "il-tlv"), visible.map { it.id })
        assertEquals(setOf("de-fra", "il-tlv"), state.selectedIds)

        // Composes with search
        val filtered = state.setSearch("Israel")
        assertEquals(listOf("il-tlv"), filtered.map { it.id })
        state.selectOnlyVisible()
        assertEquals(setOf("il-tlv"), state.selectedIds)
    }
}
