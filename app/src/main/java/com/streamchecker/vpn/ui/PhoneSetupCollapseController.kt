package com.streamchecker.vpn.ui

/**
 * Pure state machine controlling auto-collapse of VPN & Stream setup fields on Phone/Tablet
 * while a test sweep is running, while still allowing manual peek/expand and auto-restoring
 * when the run stops or finishes.
 */
class PhoneSetupCollapseController {

    private var wasRunning: Boolean = false
    var userExpandedWhileRunning: Boolean = false
        private set

    data class VisibilityState(
        val showSetupFields: Boolean,
        val showCollapsedBar: Boolean,
        val toggleLabel: String
    )

    fun onRunnerStateChanged(isRunning: Boolean): VisibilityState {
        if (isRunning && !wasRunning) {
            // New test run started -> automatically collapse VPN & Stream fields
            userExpandedWhileRunning = false
        } else if (!isRunning && wasRunning) {
            // Run finished/stopped -> reset manual toggle and re-expand setup fields
            userExpandedWhileRunning = false
        }
        wasRunning = isRunning
        return currentState(isRunning)
    }

    fun toggleWhileRunning(isRunning: Boolean): VisibilityState {
        if (isRunning) {
            userExpandedWhileRunning = !userExpandedWhileRunning
        } else {
            userExpandedWhileRunning = false
        }
        return currentState(isRunning)
    }

    fun currentState(isRunning: Boolean): VisibilityState {
        if (!isRunning) {
            return VisibilityState(
                showSetupFields = true,
                showCollapsedBar = false,
                toggleLabel = "Hide \u25B4"
            )
        }
        return VisibilityState(
            showSetupFields = userExpandedWhileRunning,
            showCollapsedBar = true,
            toggleLabel = if (userExpandedWhileRunning) "Hide \u25B4" else "Show \u25BE"
        )
    }
}
