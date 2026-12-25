package com.streamchecker.vpn.runner

import com.streamchecker.vpn.model.LocationTestResult
import com.streamchecker.vpn.model.RunnerSnapshot
import com.streamchecker.vpn.model.VpnServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object TestRunnerRepository {

    private val _snapshot = MutableStateFlow(RunnerSnapshot())
    val snapshot: StateFlow<RunnerSnapshot> = _snapshot.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun markStarting(
        message: String,
        initialServers: List<VpnServer> = emptyList()
    ) {
        _snapshot.update { prev ->
            val previewResults = if (initialServers.isNotEmpty()) {
                initialServers.map { server ->
                    LocationTestResult(
                        location = server.displayName(),
                        server = server
                    )
                }
            } else {
                prev.results
            }
            RunnerSnapshot(
                isRunning = true,
                isPaused = false,
                stopOnFirstWorking = prev.stopOnFirstWorking,
                connectedWireGuardServer = prev.connectedWireGuardServer,
                currentLocation = null,
                currentIndex = 0,
                totalLocations = 0,
                etaRemainingMs = null,
                statusMessage = message,
                results = previewResults,
                workingLocationFound = null
            )
        }
        log(message)
    }

    fun resetForRun(locations: List<String>, stopOnFirstWorking: Boolean = false) {
        _snapshot.update { prev ->
            RunnerSnapshot(
                isRunning = true,
                isPaused = false,
                stopOnFirstWorking = stopOnFirstWorking,
                connectedWireGuardServer = prev.connectedWireGuardServer,
                currentLocation = null,
                currentIndex = 0,
                totalLocations = locations.size,
                etaRemainingMs = null,
                statusMessage = "Starting test across ${locations.size} location(s)...",
                results = locations.map { LocationTestResult(location = it) },
                workingLocationFound = null
            )
        }
        _logs.value = emptyList()
        log("Started test run (${locations.size} locations)")
    }

    fun resetForServerRun(servers: List<VpnServer>, stopOnFirstWorking: Boolean = false) {
        _snapshot.update { prev ->
            RunnerSnapshot(
                isRunning = true,
                isPaused = false,
                stopOnFirstWorking = stopOnFirstWorking,
                connectedWireGuardServer = prev.connectedWireGuardServer,
                currentLocation = null,
                currentIndex = 0,
                totalLocations = servers.size,
                etaRemainingMs = null,
                statusMessage = "Starting test across ${servers.size} location(s)...",
                results = servers.map { server ->
                    LocationTestResult(
                        location = server.displayName(),
                        server = server
                    )
                },
                workingLocationFound = null
            )
        }
        _logs.value = emptyList()
        log("Started test run (${servers.size} locations)")
    }

    fun updateStatus(
        message: String,
        currentLocation: String? = _snapshot.value.currentLocation,
        currentIndex: Int = _snapshot.value.currentIndex
    ) {
        _snapshot.update {
            it.copy(
                currentLocation = currentLocation,
                currentIndex = currentIndex,
                statusMessage = message
            )
        }
        log(message)
    }

    fun setPaused(paused: Boolean, message: String? = null) {
        _snapshot.update {
            it.copy(
                isPaused = paused,
                statusMessage = message ?: it.statusMessage
            )
        }
        if (message != null) log(message)
    }

    fun updateEta(remainingMs: Long?) {
        _snapshot.update { it.copy(etaRemainingMs = remainingMs) }
    }

    fun setConnectedWireGuardServer(label: String?) {
        _snapshot.update { it.copy(connectedWireGuardServer = label) }
    }

    fun updateResult(result: LocationTestResult) {
        _snapshot.update { snap ->
            val updated = snap.results.toMutableList()
            val idx = updated.indexOfFirst { it.location.equals(result.location, ignoreCase = true) }
            if (idx >= 0) {
                updated[idx] = result
            } else {
                updated.add(0, result)
            }
            snap.copy(results = updated)
        }
    }

    fun markFinished(message: String, workingLocation: String? = null) {
        _snapshot.update {
            it.copy(
                isRunning = false,
                isPaused = false,
                etaRemainingMs = null,
                statusMessage = message,
                workingLocationFound = workingLocation ?: it.workingLocationFound
            )
        }
        log(message)
    }

    fun log(message: String) {
        val stamp = timeFormat.format(Date())
        val line = "[$stamp] $message"
        _logs.update { existing ->
            (existing + line).takeLast(300)
        }
    }
}
