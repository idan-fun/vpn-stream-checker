package com.streamchecker.vpn.runner

import com.streamchecker.vpn.model.VpnServer
import com.streamchecker.vpn.model.VpnVendor
import com.streamchecker.vpn.ui.GeoLocationLookup
import com.streamchecker.vpn.ui.GeoPoint
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure JVM helper that orders target VPN servers for faster working-route discovery:
 *  1. Previously working servers ("Last Worked") come first, sorted by lowest load.
 *  2. Remaining servers are ordered by a blend of geographic proximity (when user coordinates
 *     are known) and low server load so nearby, uncongested routes are probed before distant
 *     or heavily loaded servers.
 */
object SmartServerOrderer {

    fun orderServers(
        servers: List<VpnServer>,
        lastWorkedIds: Set<String>,
        smartOrderEnabled: Boolean,
        userPoint: GeoPoint? = null
    ): List<VpnServer> {
        if (!smartOrderEnabled || servers.size <= 1) return servers

        val normalizedLastWorked = lastWorkedIds.map { it.lowercase() }.toSet()

        fun effectiveLoad(server: VpnServer): Int {
            if (server.vendor == VpnVendor.CUSTOM && server.load <= 0) return 45
            return server.load.coerceIn(0, 100)
        }

        fun distanceKm(server: VpnServer): Double {
            if (userPoint == null) return 0.0
            val pt = GeoLocationLookup.resolveCoordinates(server)
            return haversineKm(userPoint.latitude, userPoint.longitude, pt.latitude, pt.longitude)
        }

        // Combined priority score for non-last-worked servers (lower = tested earlier).
        // When user coordinates are known: proximity (0..100 scaled to 12,000 km) has 65% weight
        // and server load (0..100) has 35% weight so nearby low-load servers always come first.
        fun nonWorkedScore(server: VpnServer): Double {
            val loadNorm = effectiveLoad(server).toDouble()
            if (userPoint == null) return loadNorm
            val distNorm = (distanceKm(server) / 120.0).coerceIn(0.0, 100.0)
            return distNorm * 0.65 + loadNorm * 0.35
        }

        val lastWorked = mutableListOf<VpnServer>()
        val others = mutableListOf<VpnServer>()
        for (srv in servers) {
            val isLast = normalizedLastWorked.contains(srv.id.lowercase()) ||
                normalizedLastWorked.contains(srv.endpointHost.lowercase())
            if (isLast) lastWorked.add(srv) else others.add(srv)
        }

        val sortedLastWorked = lastWorked.sortedWith(
            compareBy<VpnServer> { effectiveLoad(it) }
                .thenBy { distanceKm(it) }
                .thenBy { it.displayName().lowercase() }
        )
        val sortedOthers = others.sortedWith(
            compareBy<VpnServer> { nonWorkedScore(it) }
                .thenBy { effectiveLoad(it) }
                .thenBy { it.displayName().lowercase() }
        )

        return sortedLastWorked + sortedOthers
    }

    internal fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return r * c
    }
}
