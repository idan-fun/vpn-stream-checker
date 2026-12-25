package com.streamchecker.vpn.ui

import kotlin.math.min

data class TvCombinedCardPlan(
    val visibleWorkingCount: Int,
    val visibleOtherCount: Int,
    val hiddenWorkingCount: Int,
    val hiddenOtherCount: Int
) {
    val totalHidden: Int get() = hiddenWorkingCount + hiddenOtherCount
}

/**
 * Pure JVM layout budget calculator guaranteeing the TV combined Locations + Latency/Speed card
 * NEVER overflows its fixed card height and displays everything cleanly without scrolling.
 */
object TvCombinedCardLayoutPlanner {

    fun computePlan(
        availableHeightPx: Int,
        workingCount: Int,
        otherCount: Int,
        workingRowHeightPx: Int,
        pillRowHeightPx: Int,
        footerHeightPx: Int,
        pillColumns: Int = 2,
        hasActiveTestingInOther: Boolean = false
    ): TvCombinedCardPlan {
        if (availableHeightPx <= 0 || workingRowHeightPx <= 0 || pillRowHeightPx <= 0) {
            return TvCombinedCardPlan(0, 0, workingCount, otherCount)
        }
        val cols = pillColumns.coerceAtLeast(1)

        // First try fitting EVERYTHING with no footer needed
        val allOtherRows = if (otherCount <= 0) 0 else (otherCount + cols - 1) / cols
        val fullHeightNeeded = workingCount * workingRowHeightPx + allOtherRows * pillRowHeightPx
        if (fullHeightNeeded <= availableHeightPx) {
            return TvCombinedCardPlan(
                visibleWorkingCount = workingCount,
                visibleOtherCount = otherCount,
                hiddenWorkingCount = 0,
                hiddenOtherCount = 0
            )
        }

        // Overflow would occur -> reserve footerHeightPx for compact "+N more on map" notice
        val usableHeight = (availableHeightPx - footerHeightPx).coerceAtLeast(0)

        // Reserve space for at least 1 row of "other" pills if a location is actively being tested
        // (and there is room for at least 1 working row + 1 pill row)
        val reserveOtherRowPx = if (hasActiveTestingInOther && otherCount > 0 &&
            usableHeight >= workingRowHeightPx + pillRowHeightPx
        ) {
            pillRowHeightPx
        } else {
            0
        }

        val maxWorkingByHeight = ((usableHeight - reserveOtherRowPx).coerceAtLeast(0)) / workingRowHeightPx
        val visibleWorking = min(workingCount, maxWorkingByHeight)
        val remainingHeight = (usableHeight - visibleWorking * workingRowHeightPx).coerceAtLeast(0)
        val maxOtherRows = remainingHeight / pillRowHeightPx
        val visibleOther = min(otherCount, maxOtherRows * cols)

        return TvCombinedCardPlan(
            visibleWorkingCount = visibleWorking,
            visibleOtherCount = visibleOther,
            hiddenWorkingCount = (workingCount - visibleWorking).coerceAtLeast(0),
            hiddenOtherCount = (otherCount - visibleOther).coerceAtLeast(0)
        )
    }
}
