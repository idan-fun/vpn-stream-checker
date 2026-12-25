package com.streamchecker.vpn.ui

import com.streamchecker.vpn.model.LocationTestResult
import com.streamchecker.vpn.model.TestStatus
import com.streamchecker.vpn.model.VpnServer
import kotlin.math.roundToInt

enum class ComparisonSortMode {
    LOWEST_LATENCY,
    HIGHEST_SPEED
}

data class WorkingComparisonRow(
    val rank: Int,
    val location: String,
    val server: VpnServer?,
    val latencyMs: Long,
    val speedKbps: Int,
    val latencyDeltaMs: Long,
    val latencyScorePercent: Int,
    val speedPercentOfMax: Int,
    val isLowestLatency: Boolean,
    val isHighestSpeed: Boolean
)

data class WorkingComparisonSummary(
    val sortMode: ComparisonSortMode,
    val lowestLatency: WorkingComparisonRow,
    val highestSpeed: WorkingComparisonRow,
    val rows: List<WorkingComparisonRow>
)

/**
 * Pure helper computing a latency & speed comparison across working locations
 * whenever stopOnFirstWorking is disabled and 2+ locations passed.
 */
object WorkingComparisonHelper {

    fun build(
        results: List<LocationTestResult>,
        stopOnFirstWorking: Boolean,
        sortMode: ComparisonSortMode = ComparisonSortMode.LOWEST_LATENCY
    ): WorkingComparisonSummary? {
        if (stopOnFirstWorking) return null
        val summary = buildForGraph(results, sortMode) ?: return null
        return if (summary.rows.size >= 2) summary else null
    }

    /**
     * Builds latency & speed metrics for 1 or more working locations (used by the TV & Phone graph).
     */
    fun buildForGraph(
        results: List<LocationTestResult>,
        sortMode: ComparisonSortMode = ComparisonSortMode.LOWEST_LATENCY
    ): WorkingComparisonSummary? {
        val working = results.filter { it.status == TestStatus.PASS && it.check != null }
        if (working.isEmpty()) return null

        data class RawEntry(
            val location: String,
            val server: VpnServer?,
            val latencyMs: Long,
            val speedKbps: Int
        )

        val entries = working.map { res ->
            val check = res.check!!
            val effectiveLatency = when {
                check.streamTtfbMs > 0L -> check.streamTtfbMs
                check.playlistLatencyMs > 0L -> check.playlistLatencyMs
                else -> 1L
            }
            RawEntry(
                location = res.server?.displayName() ?: res.location,
                server = res.server,
                latencyMs = effectiveLatency,
                speedKbps = check.streamSpeedKbps.coerceAtLeast(0)
            )
        }

        val bestLatencyEntry = entries.minWith(
            compareBy<RawEntry> { it.latencyMs }.thenByDescending { it.speedKbps }
        )
        val bestSpeedEntry = entries.maxWith(
            compareBy<RawEntry> { it.speedKbps }.thenBy { -it.latencyMs }
        )

        val minLatencyMs = bestLatencyEntry.latencyMs.coerceAtLeast(1L)
        val maxSpeedKbps = bestSpeedEntry.speedKbps

        val sorted = when (sortMode) {
            ComparisonSortMode.LOWEST_LATENCY ->
                entries.sortedWith(compareBy<RawEntry> { it.latencyMs }.thenByDescending { it.speedKbps })
            ComparisonSortMode.HIGHEST_SPEED ->
                entries.sortedWith(compareByDescending<RawEntry> { it.speedKbps }.thenBy { it.latencyMs })
        }

        val rows = sorted.mapIndexed { idx, entry ->
            val latencyScore = ((minLatencyMs.toDouble() / entry.latencyMs.coerceAtLeast(1L).toDouble()) * 100.0)
                .roundToInt()
                .coerceIn(10, 100)
            val speedPct = if (maxSpeedKbps > 0) {
                ((entry.speedKbps.toDouble() / maxSpeedKbps.toDouble()) * 100.0)
                    .roundToInt()
                    .coerceIn(0, 100)
            } else {
                0
            }
            WorkingComparisonRow(
                rank = idx + 1,
                location = entry.location,
                server = entry.server,
                latencyMs = entry.latencyMs,
                speedKbps = entry.speedKbps,
                latencyDeltaMs = (entry.latencyMs - minLatencyMs).coerceAtLeast(0L),
                latencyScorePercent = latencyScore,
                speedPercentOfMax = speedPct,
                isLowestLatency = entry.location == bestLatencyEntry.location &&
                    entry.latencyMs == bestLatencyEntry.latencyMs,
                isHighestSpeed = entry.location == bestSpeedEntry.location &&
                    entry.speedKbps == bestSpeedEntry.speedKbps
            )
        }

        val lowestLatencyRow = rows.first { it.isLowestLatency }
        val highestSpeedRow = rows.first { it.isHighestSpeed }

        return WorkingComparisonSummary(
            sortMode = sortMode,
            lowestLatency = lowestLatencyRow,
            highestSpeed = highestSpeedRow,
            rows = rows
        )
    }

    fun formatLatencyLabel(row: WorkingComparisonRow): String {
        return if (row.latencyDeltaMs == 0L) {
            "${row.latencyMs}ms (Best)"
        } else {
            "${row.latencyMs}ms (+${row.latencyDeltaMs}ms)"
        }
    }

    fun formatSpeedLabel(row: WorkingComparisonRow): String {
        return if (row.speedKbps >= 1000) {
            val mbps = row.speedKbps / 1000.0
            String.format(java.util.Locale.US, "%.1f Mbps (%d%%)", mbps, row.speedPercentOfMax)
        } else {
            "${row.speedKbps} kbps (${row.speedPercentOfMax}%)"
        }
    }

    fun formatTextReport(summary: WorkingComparisonSummary): String {
        val sb = StringBuilder()
        sb.appendLine("Working Locations Comparison (${summary.rows.size} working)")
        sb.appendLine("  Lowest Latency: ${summary.lowestLatency.location} (${summary.lowestLatency.latencyMs}ms)")
        sb.appendLine("  Highest Speed:  ${summary.highestSpeed.location} (${summary.highestSpeed.speedKbps} kbps)")
        for (row in summary.rows) {
            sb.appendLine(
                "  #${row.rank} ${row.location}: ${formatLatencyLabel(row)} | ${row.speedKbps} kbps (${row.speedPercentOfMax}%)"
            )
        }
        return sb.toString()
    }
}
