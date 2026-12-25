package com.streamchecker.vpn.runner

import com.streamchecker.vpn.model.LocationTestResult
import com.streamchecker.vpn.model.TestStatus

/**
 * Pure helper that updates the set of "Last Worked" server IDs based on completed test outcomes.
 * - Passing servers are added.
 * - Servers that failed when tested (FAIL / PLAYLIST_ONLY_OK / VPN_ERROR) are removed.
 * - Servers not tested in this run (or still pending/running/skipped) retain their previous state.
 */
object LastWorkedTracker {

    private val FAILURE_STATUSES = setOf(
        TestStatus.FAIL,
        TestStatus.PLAYLIST_ONLY_OK,
        TestStatus.VPN_ERROR
    )

    fun applySingleResult(
        previousIds: Set<String>,
        serverId: String,
        status: TestStatus
    ): Set<String> {
        if (serverId.isBlank()) return previousIds
        return when {
            status == TestStatus.PASS -> previousIds + serverId
            status in FAILURE_STATUSES -> previousIds - serverId
            else -> previousIds
        }
    }

    fun mergeRunResults(
        previousIds: Set<String>,
        results: List<LocationTestResult>
    ): Set<String> {
        val updated = previousIds.toMutableSet()
        for (res in results) {
            val id = res.server?.id?.takeIf { it.isNotBlank() } ?: continue
            when {
                res.status == TestStatus.PASS -> updated.add(id)
                res.status in FAILURE_STATUSES -> updated.remove(id)
            }
        }
        return updated
    }
}
