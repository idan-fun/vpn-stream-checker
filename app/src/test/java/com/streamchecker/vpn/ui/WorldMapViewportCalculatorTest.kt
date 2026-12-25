package com.streamchecker.vpn.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldMapViewportCalculatorTest {

    private fun pin(id: String, lat: Double, lon: Double) = WorldMapPin(
        id = id,
        label = id,
        shortLabel = id,
        latitude = lat,
        longitude = lon,
        status = MapPinStatus.QUEUED
    )

    @Test
    fun emptyAndGlobalPinsUseFullWorldViewport() {
        assertEquals(MapViewport.WORLD, WorldMapViewportCalculator.computeTargetViewport(emptyList(), 1.8f))

        val globalPins = listOf(
            pin("New York", 40.71, -74.0),
            pin("Frankfurt", 50.11, 8.68),
            pin("Tokyo", 35.68, 139.69),
            pin("Sydney", -33.86, 151.21)
        )
        val vp = WorldMapViewportCalculator.computeTargetViewport(globalPins, 1.8f)
        assertEquals(MapViewport.WORLD, vp)
        assertEquals(1.0, vp.zoomFactor, 0.01)
    }

    @Test
    fun europePinsZoomIntoEuropeanRegionAndContainAllPins() {
        val europePins = listOf(
            pin("London", 51.5, -0.12),
            pin("Amsterdam", 52.37, 4.89),
            pin("Frankfurt", 50.11, 8.68),
            pin("Madrid", 40.42, -3.70),
            pin("Stockholm", 59.33, 18.06)
        )
        val vp = WorldMapViewportCalculator.computeTargetViewport(europePins, 1.7f)
        assertTrue("Expected noticeable zoom into Europe, got ${vp.zoomFactor}x", vp.zoomFactor >= 2.0)
        for (p in europePins) {
            assertTrue("${p.id} lon should be inside viewport", p.longitude in vp.minLon..vp.maxLon)
            assertTrue("${p.id} lat should be inside viewport", p.latitude in vp.minLat..vp.maxLat)
        }
    }

    @Test
    fun singleLocationZoomsCleanlyWithMinimumContextSpan() {
        val single = listOf(pin("Tel Aviv", 32.08, 34.78))
        val vp = WorldMapViewportCalculator.computeTargetViewport(single, 1.6f)
        assertTrue("Single city should zoom in significantly (got ${vp.zoomFactor}x)", vp.zoomFactor >= 4.0)
        assertTrue("Should keep at least 42 deg lon context", vp.lonSpan >= 42.0)
        assertTrue("Should keep at least 26 deg lat context", vp.latSpan >= 26.0)
        assertTrue(34.78 in vp.minLon..vp.maxLon)
        assertTrue(32.08 in vp.minLat..vp.maxLat)
    }
}
