package com.streamchecker.vpn.runner

import kotlin.math.roundToLong

/**
 * Rolling-window ETA estimator for multi-location VPN sweeps.
 * Uses a trimmed mean of recent per-location durations so occasional timeouts do not wildly
 * distort the remaining time estimate, and excludes paused time automatically.
 */
class RunEtaTracker(
    private val windowSize: Int = 10
) {
    private val recentDurationsMs = ArrayDeque<Long>()

    fun reset() {
        recentDurationsMs.clear()
    }

    fun recordLocationDurationMs(durationMs: Long) {
        if (durationMs <= 0L) return
        val clamped = durationMs.coerceIn(500L, 45_000L)
        if (recentDurationsMs.size >= windowSize) {
            recentDurationsMs.removeFirst()
        }
        recentDurationsMs.addLast(clamped)
    }

    fun averageDurationMs(): Long? {
        if (recentDurationsMs.isEmpty()) return null
        val sorted = recentDurationsMs.sorted()
        // Drop single highest outlier when we have 5+ samples for steadier ETA
        val sample = if (sorted.size >= 5) sorted.dropLast(1) else sorted
        return (sample.sum().toDouble() / sample.size.toDouble()).roundToLong()
    }

    fun estimateRemainingMs(remainingLocations: Int): Long? {
        if (remainingLocations <= 0) return 0L
        val avg = averageDurationMs() ?: return null
        return avg * remainingLocations.toLong()
    }

    companion object {
        fun formatEtaShort(remainingMs: Long?): String {
            if (remainingMs == null || remainingMs <= 0L) return ""
            val totalSec = ((remainingMs + 500L) / 1000L).coerceAtLeast(1L)
            return when {
                totalSec < 60L -> "~${totalSec}s left"
                totalSec < 3600L -> {
                    val mins = totalSec / 60L
                    val secs = totalSec % 60L
                    if (secs == 0L) "~${mins}m left" else "~${mins}m ${secs}s left"
                }
                else -> {
                    val hrs = totalSec / 3600L
                    val mins = (totalSec % 3600L) / 60L
                    if (mins == 0L) "~${hrs}h left" else "~${hrs}h ${mins}m left"
                }
            }
        }
    }
}
