package com.streamchecker.vpn.ui

import com.streamchecker.vpn.model.LocationTestResult
import com.streamchecker.vpn.model.TestStatus
import com.streamchecker.vpn.model.VpnServer
import com.streamchecker.vpn.model.VpnVendor
import kotlin.math.roundToInt

enum class ComparisonSortMode {
    BEST_OVERALL,
    LOWEST_LATENCY,
    HIGHEST_SPEED,
    LOWEST_LOAD
}

enum class StreamQualityTier(val badge: String, val label: String) {
    UHD_4K("4K", "4K UHD ready"),
    FHD_1080P("FHD", "1080p Full HD ready"),
    HD_720P("HD", "720p HD ready"),
    SD("SD", "SD ready"),
    UNKNOWN("", "Unknown")
}

data class WorkingComparisonRow(
    val rank: Int,
    val location: String,
    val server: VpnServer?,
    val latencyMs: Long,
    val speedKbps: Int,
    val serverLoadPercent: Int? = null,
    val latencyDeltaMs: Long,
    val latencyScorePercent: Int,
    val speedPercentOfMax: Int,
    val overallScorePercent: Int = 0,
    val qualityTier: StreamQualityTier = StreamQualityTier.UNKNOWN,
    val isLowestLatency: Boolean,
    val isHighestSpeed: Boolean,
    val isLowestLoad: Boolean = false,
    val isBestOverall: Boolean = false
)

data class WorkingComparisonSummary(
    val sortMode: ComparisonSortMode,
    val lowestLatency: WorkingComparisonRow,
    val highestSpeed: WorkingComparisonRow,
    val lowestLoad: WorkingComparisonRow? = null,
    val bestOverall: WorkingComparisonRow = lowestLatency,
    val rows: List<WorkingComparisonRow>
)

/**
 * Pure helper computing a latency, speed, server load & overall quality comparison
 * across working locations whenever stopOnFirstWorking is disabled and 2+ locations passed.
 */
object WorkingComparisonHelper {

    fun classifyQualityTier(speedKbps: Int): StreamQualityTier = when {
        speedKbps >= 15_000 -> StreamQualityTier.UHD_4K
        speedKbps >= 5_000 -> StreamQualityTier.FHD_1080P
        speedKbps >= 2_000 -> StreamQualityTier.HD_720P
        speedKbps > 0 -> StreamQualityTier.SD
        else -> StreamQualityTier.UNKNOWN
    }

    fun computeOverallScore(
        latencyScorePercent: Int,
        speedPercentOfMax: Int,
        speedKbps: Int,
        serverLoadPercent: Int?
    ): Int {
        // Blend relative speed with absolute bitrate floor so slow servers don't get inflated when max is low
        val absSpeedScore = ((speedKbps.toDouble() / 15_000.0) * 100.0).coerceIn(0.0, 100.0)
        val blendedSpeed = speedPercentOfMax * 0.65 + absSpeedScore * 0.35
        val loadScore = if (serverLoadPercent != null) (100 - serverLoadPercent).coerceIn(0, 100).toDouble() else 65.0
        return (latencyScorePercent * 0.45 + blendedSpeed * 0.40 + loadScore * 0.15)
            .roundToInt()
            .coerceIn(1, 100)
    }

    fun build(
        results: List<LocationTestResult>,
        stopOnFirstWorking: Boolean,
        sortMode: ComparisonSortMode = ComparisonSortMode.BEST_OVERALL
    ): WorkingComparisonSummary? {
        if (stopOnFirstWorking) return null
        val summary = buildForGraph(results, sortMode) ?: return null
        return if (summary.rows.size >= 2) summary else null
    }

    /**
     * Builds latency, speed, load & overall quality metrics for 1 or more working locations.
     */
    fun buildForGraph(
        results: List<LocationTestResult>,
        sortMode: ComparisonSortMode = ComparisonSortMode.BEST_OVERALL
    ): WorkingComparisonSummary? {
        val working = results.filter { it.status == TestStatus.PASS && it.check != null }
        if (working.isEmpty()) return null

        data class RawEntry(
            val location: String,
            val server: VpnServer?,
            val latencyMs: Long,
            val speedKbps: Int,
            val loadPercent: Int?,
            var latencyScore: Int = 100,
            var speedPct: Int = 100,
            var overallScore: Int = 100
        )

        val entries = working.map { res ->
            val check = res.check!!
            val effectiveLatency = when {
                check.streamTtfbMs > 0L -> check.streamTtfbMs
                check.playlistLatencyMs > 0L -> check.playlistLatencyMs
                else -> 1L
            }
            val loadPct = res.server?.let { srv ->
                if (srv.vendor == VpnVendor.CUSTOM && srv.load <= 0) null
                else srv.load.coerceIn(0, 100)
            }
            RawEntry(
                location = res.server?.displayName() ?: res.location,
                server = res.server,
                latencyMs = effectiveLatency,
                speedKbps = check.streamSpeedKbps.coerceAtLeast(0),
                loadPercent = loadPct
            )
        }

        val bestLatencyEntry = entries.minWith(
            compareBy<RawEntry> { it.latencyMs }.thenByDescending { it.speedKbps }
        )
        val bestSpeedEntry = entries.maxWith(
            compareBy<RawEntry> { it.speedKbps }.thenBy { -it.latencyMs }
        )
        val bestLoadEntry = entries
            .filter { it.loadPercent != null }
            .minWithOrNull(
                compareBy<RawEntry> { it.loadPercent!! }
                    .thenBy { it.latencyMs }
                    .thenByDescending { it.speedKbps }
            )

        val minLatencyMs = bestLatencyEntry.latencyMs.coerceAtLeast(1L)
        val maxSpeedKbps = bestSpeedEntry.speedKbps

        for (entry in entries) {
            entry.latencyScore = ((minLatencyMs.toDouble() / entry.latencyMs.coerceAtLeast(1L).toDouble()) * 100.0)
                .roundToInt()
                .coerceIn(10, 100)
            entry.speedPct = if (maxSpeedKbps > 0) {
                ((entry.speedKbps.toDouble() / maxSpeedKbps.toDouble()) * 100.0)
                    .roundToInt()
                    .coerceIn(0, 100)
            } else {
                0
            }
            entry.overallScore = computeOverallScore(
                latencyScorePercent = entry.latencyScore,
                speedPercentOfMax = entry.speedPct,
                speedKbps = entry.speedKbps,
                serverLoadPercent = entry.loadPercent
            )
        }

        val bestOverallEntry = entries.maxWith(
            compareBy<RawEntry> { it.overallScore }
                .thenByDescending { it.speedKbps }
                .thenBy { -it.latencyMs }
        )

        val sorted = when (sortMode) {
            ComparisonSortMode.BEST_OVERALL ->
                entries.sortedWith(
                    compareByDescending<RawEntry> { it.overallScore }
                        .thenBy { it.latencyMs }
                        .thenByDescending { it.speedKbps }
                )
            ComparisonSortMode.LOWEST_LATENCY ->
                entries.sortedWith(compareBy<RawEntry> { it.latencyMs }.thenByDescending { it.speedKbps })
            ComparisonSortMode.HIGHEST_SPEED ->
                entries.sortedWith(compareByDescending<RawEntry> { it.speedKbps }.thenBy { it.latencyMs })
            ComparisonSortMode.LOWEST_LOAD ->
                entries.sortedWith(
                    compareBy<RawEntry> { it.loadPercent ?: Int.MAX_VALUE }
                        .thenBy { it.latencyMs }
                        .thenByDescending { it.speedKbps }
                )
        }

        val rows = sorted.mapIndexed { idx, entry ->
            WorkingComparisonRow(
                rank = idx + 1,
                location = entry.location,
                server = entry.server,
                latencyMs = entry.latencyMs,
                speedKbps = entry.speedKbps,
                serverLoadPercent = entry.loadPercent,
                latencyDeltaMs = (entry.latencyMs - minLatencyMs).coerceAtLeast(0L),
                latencyScorePercent = entry.latencyScore,
                speedPercentOfMax = entry.speedPct,
                overallScorePercent = entry.overallScore,
                qualityTier = classifyQualityTier(entry.speedKbps),
                isLowestLatency = entry.location == bestLatencyEntry.location &&
                    entry.latencyMs == bestLatencyEntry.latencyMs,
                isHighestSpeed = entry.location == bestSpeedEntry.location &&
                    entry.speedKbps == bestSpeedEntry.speedKbps,
                isLowestLoad = bestLoadEntry != null &&
                    entry.loadPercent != null &&
                    entry.location == bestLoadEntry.location &&
                    entry.loadPercent == bestLoadEntry.loadPercent,
                isBestOverall = entry.location == bestOverallEntry.location &&
                    entry.overallScore == bestOverallEntry.overallScore
            )
        }

        val lowestLatencyRow = rows.first { it.isLowestLatency }
        val highestSpeedRow = rows.first { it.isHighestSpeed }
        val lowestLoadRow = rows.firstOrNull { it.isLowestLoad }
        val bestOverallRow = rows.first { it.isBestOverall }

        return WorkingComparisonSummary(
            sortMode = sortMode,
            lowestLatency = lowestLatencyRow,
            highestSpeed = highestSpeedRow,
            lowestLoad = lowestLoadRow,
            bestOverall = bestOverallRow,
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

    fun formatLoadLabel(row: WorkingComparisonRow): String {
        val load = row.serverLoadPercent ?: return "N/A"
        return if (row.isLowestLoad) "$load% (Best)" else "$load%"
    }

    fun formatTextReport(summary: WorkingComparisonSummary): String {
        val sb = StringBuilder()
        sb.appendLine("Working Locations Comparison (${summary.rows.size} working)")
        val bestBadge = summary.bestOverall.qualityTier.badge.takeIf { it.isNotBlank() }?.let { " • $it" } ?: ""
        sb.appendLine("  Best Overall:   ${summary.bestOverall.location} (${summary.bestOverall.overallScorePercent}/100$bestBadge)")
        sb.appendLine("  Lowest Latency: ${summary.lowestLatency.location} (${summary.lowestLatency.latencyMs}ms)")
        sb.appendLine("  Highest Speed:  ${summary.highestSpeed.location} (${summary.highestSpeed.speedKbps} kbps)")
        summary.lowestLoad?.let { loadBest ->
            sb.appendLine("  Lowest Load:    ${loadBest.location} (${loadBest.serverLoadPercent}%)")
        }
        for (row in summary.rows) {
            val loadPart = row.serverLoadPercent?.let { " | Load $it%" } ?: ""
            val tierPart = row.qualityTier.badge.takeIf { it.isNotBlank() }?.let { " [$it]" } ?: ""
            sb.appendLine(
                "  #${row.rank} ${row.location}$tierPart (Score ${row.overallScorePercent}): ${formatLatencyLabel(row)} | ${row.speedKbps} kbps (${row.speedPercentOfMax}%)$loadPart"
            )
        }
        return sb.toString()
    }
}
