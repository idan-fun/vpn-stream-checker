package com.streamchecker.vpn.vpn

import android.content.Context
import android.content.Intent
import com.streamchecker.vpn.model.VpnServer
import com.streamchecker.vpn.runner.TestRunnerRepository
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.StringReader
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Universal WireGuard VPN tunnel manager supporting any vendor (Surfshark, NordVPN, Mullvad,
 * IVPN, Proton VPN, Windscribe, AirVPN, or custom .conf profiles) via Android's standard VpnService.
 */
object WireGuardVpnManager {

    private const val TUNNEL_NAME = "vpn_stream_checker"

    @Volatile
    private var backend: GoBackend? = null

    @Volatile
    var activeServer: VpnServer? = null
        private set

    private val tunnel = object : Tunnel {
        override fun getName(): String = TUNNEL_NAME
        override fun onStateChange(newState: Tunnel.State) {
            TestRunnerRepository.log("WireGuard tunnel state -> $newState")
        }
    }

    private fun getBackend(context: Context): GoBackend {
        return backend ?: synchronized(this) {
            backend ?: GoBackend(context.applicationContext).also { backend = it }
        }
    }

    fun prepareVpnIntent(context: Context): Intent? = GoBackend.VpnService.prepare(context)

    fun isTunnelUp(context: Context): Boolean {
        return try {
            getBackend(context).getState(tunnel) == Tunnel.State.UP
        } catch (_: Exception) {
            false
        }
    }

    fun getRxBytes(context: Context): Long {
        return try {
            getBackend(context).getStatistics(tunnel).totalRx()
        } catch (_: Exception) {
            0L
        }
    }

    fun getTxBytes(context: Context): Long {
        return try {
            getBackend(context).getStatistics(tunnel).totalTx()
        } catch (_: Exception) {
            0L
        }
    }

    private val dnsCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun clearDnsCache() {
        dnsCache.clear()
    }

    fun prefetchHostDns(hostname: String) {
        val clean = hostname.trim()
        if (clean.isEmpty() || dnsCache.containsKey(clean)) return
        resolveIpv4OrHostname(clean)
    }

    suspend fun connect(
        context: Context,
        fallbackPrivateKey: String,
        fallbackAddress: String,
        fallbackDns: String,
        server: VpnServer,
        isFirstInRun: Boolean = false
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val wgBackend = getBackend(context)

        val effectiveKey = (server.privateKeyOverride ?: fallbackPrivateKey).trim()
        val effectiveAddr = (server.addressOverride ?: fallbackAddress.ifBlank { server.vendor.defaultAddress }).trim()
        val effectiveDns = (server.dnsOverride ?: fallbackDns.ifBlank { server.vendor.defaultDns }).trim()

        if (effectiveKey.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Missing WireGuard PrivateKey"))
        }
        if (effectiveAddr.isEmpty()) {
            return@withContext Result.failure(
                IllegalArgumentException(
                    "Missing Interface Address for ${server.vendor.displayName} — import any .conf file from ${server.vendor.displayName}"
                )
            )
        }

        val resolvedHost = resolveIpv4OrHostname(server.endpointHost)

        try {
            if (wgBackend.getState(tunnel) == Tunnel.State.UP) {
                wgBackend.setState(tunnel, Tunnel.State.DOWN, null)
                activeServer = null
                delay(120)
            }
        } catch (_: Exception) {
        }

        var lastError: Throwable? = null
        val maxAttempts = 2

        for (attempt in 1..maxAttempts) {
            try {
                val configText = buildWireGuardConfigText(
                    privateKey = effectiveKey,
                    interfaceAddress = effectiveAddr,
                    dns = effectiveDns,
                    server = server,
                    endpointHost = resolvedHost
                )
                val parsedConfig = Config.parse(BufferedReader(StringReader(configText)))
                wgBackend.setState(tunnel, Tunnel.State.UP, parsedConfig)
                activeServer = server

                val handshakeTimeoutMs = if (isFirstInRun && attempt == 1) 4_800L else 3_200L
                if (waitForHandshake(context, handshakeTimeoutMs)) {
                    return@withContext Result.success(Unit)
                }

                val tx = getTxBytes(context)
                val rx = getRxBytes(context)
                TestRunnerRepository.log(
                    "WireGuard attempt $attempt/$maxAttempts (${server.endpointHost}:${server.endpointPort}): " +
                        "no handshake reply yet (tx=${tx}B, rx=${rx}B)"
                )

                if (attempt < maxAttempts) {
                    try {
                        wgBackend.setState(tunnel, Tunnel.State.DOWN, null)
                    } catch (_: Exception) {
                    }
                    activeServer = null
                    delay(300)
                } else {
                    return@withContext Result.success(Unit)
                }
            } catch (e: Exception) {
                lastError = e
                activeServer = null
                TestRunnerRepository.log(
                    "WireGuard attempt $attempt/$maxAttempts error (${server.endpointHost}): ${e.message}"
                )
                try {
                    wgBackend.setState(tunnel, Tunnel.State.DOWN, null)
                } catch (_: Exception) {
                }
                if (attempt < maxAttempts) {
                    delay(450)
                }
            }
        }

        Result.failure(lastError ?: IllegalStateException("WireGuard failed to connect"))
    }

    private suspend fun waitForHandshake(context: Context, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        delay(120)
        while (System.currentTimeMillis() < deadline) {
            if (getRxBytes(context) > 0L) return true
            delay(120)
        }
        return getRxBytes(context) > 0L
    }

    private fun resolveIpv4OrHostname(hostname: String): String {
        val clean = hostname.trim()
        // Skip DNS lookup if already an IPv4 literal
        if (Regex("""^\d{1,3}(\.\d{1,3}){3}$""").matches(clean)) return clean
        dnsCache[clean]?.let { return it }
        return try {
            val all = InetAddress.getAllByName(clean)
            val resolved = all.firstOrNull { it is Inet4Address }?.hostAddress ?: clean
            if (resolved != clean) {
                dnsCache[clean] = resolved
            }
            resolved
        } catch (_: Exception) {
            clean
        }
    }

    suspend fun disconnect(context: Context) = withContext(Dispatchers.IO) {
        try {
            val wgBackend = getBackend(context)
            if (wgBackend.getState(tunnel) == Tunnel.State.UP) {
                wgBackend.setState(tunnel, Tunnel.State.DOWN, null)
            }
        } catch (e: Exception) {
            TestRunnerRepository.log("WireGuard disconnect note: ${e.message}")
        } finally {
            activeServer = null
            TestRunnerRepository.setConnectedWireGuardServer(null)
        }
    }

    internal fun buildWireGuardConfigText(
        privateKey: String,
        interfaceAddress: String,
        dns: String,
        server: VpnServer,
        endpointHost: String = server.endpointHost
    ): String = buildString {
        appendLine("[Interface]")
        appendLine("PrivateKey = ${privateKey.trim()}")
        appendLine("Address = ${interfaceAddress.trim()}")
        if (dns.isNotBlank()) {
            appendLine("DNS = ${dns.trim()}")
        }
        appendLine("MTU = ${server.mtu.coerceIn(1200, 1420)}")
        appendLine()
        appendLine("[Peer]")
        appendLine("PublicKey = ${server.pubKey.trim()}")
        if (!server.presharedKey.isNullOrBlank()) {
            appendLine("PresharedKey = ${server.presharedKey.trim()}")
        }
        appendLine("AllowedIPs = 0.0.0.0/0")
        appendLine("Endpoint = ${endpointHost.trim()}:${server.endpointPort}")
        appendLine("PersistentKeepalive = 25")
    }
}
