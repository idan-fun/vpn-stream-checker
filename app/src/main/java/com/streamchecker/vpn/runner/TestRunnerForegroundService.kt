package com.streamchecker.vpn.runner

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.streamchecker.vpn.MainActivity
import com.streamchecker.vpn.model.ExitIpInfo
import com.streamchecker.vpn.model.LocationTestResult
import com.streamchecker.vpn.model.TestConfig
import com.streamchecker.vpn.model.TestStatus
import com.streamchecker.vpn.model.VpnServer
import com.streamchecker.vpn.model.VpnVendor
import com.streamchecker.vpn.network.ExitIpChecker
import com.streamchecker.vpn.network.StreamTester
import com.streamchecker.vpn.storage.PrefsStore
import com.streamchecker.vpn.ui.GeoLocationLookup
import com.streamchecker.vpn.vpn.VpnServerCatalog
import com.streamchecker.vpn.vpn.WireGuardVpnManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * Foreground Service orchestrating multi-vendor WireGuard location switching and stream testing.
 */
class TestRunnerForegroundService : Service() {

    companion object {
        const val ACTION_START_WIREGUARD_BATCH = "com.streamchecker.vpn.ACTION_START_WG_BATCH"
        const val ACTION_TEST_CURRENT_ONLY = "com.streamchecker.vpn.ACTION_TEST_CURRENT_ONLY"
        const val ACTION_CONNECT_SINGLE_WG = "com.streamchecker.vpn.ACTION_CONNECT_SINGLE_WG"
        const val ACTION_DISCONNECT_WG = "com.streamchecker.vpn.ACTION_DISCONNECT_WG"
        const val ACTION_PAUSE = "com.streamchecker.vpn.ACTION_PAUSE"
        const val ACTION_RESUME = "com.streamchecker.vpn.ACTION_RESUME"
        const val ACTION_STOP = "com.streamchecker.vpn.ACTION_STOP"

        const val EXTRA_VENDOR = "vpn_vendor"
        const val EXTRA_M3U_URL = "m3u_url"
        const val EXTRA_SELECTED_IDS = "selected_server_ids"
        const val EXTRA_TEST_ALL_LOCATIONS = "test_all_locations"
        const val EXTRA_WG_PRIVATE_KEY = "wg_private_key"
        const val EXTRA_WG_ADDRESS = "wg_address"
        const val EXTRA_WG_DNS = "wg_dns"
        const val EXTRA_USER_AGENT = "user_agent"
        const val EXTRA_CHANNEL_FILTER = "channel_filter"
        const val EXTRA_STOP_ON_FIRST = "stop_on_first"
        const val EXTRA_SMART_ORDER = "smart_test_order"
        const val EXTRA_STREAM_SAMPLE_BYTES = "stream_sample_bytes"
        const val EXTRA_SINGLE_SERVER_ID = "single_server_id"
        const val EXTRA_SINGLE_SERVER_COUNTRY = "single_server_country"
        const val EXTRA_SINGLE_SERVER_COUNTRY_CODE = "single_server_country_code"
        const val EXTRA_SINGLE_SERVER_CITY = "single_server_city"
        const val EXTRA_SINGLE_SERVER_REGION = "single_server_region"
        const val EXTRA_SINGLE_SERVER_HOST = "single_server_host"
        const val EXTRA_SINGLE_SERVER_PORT = "single_server_port"
        const val EXTRA_SINGLE_SERVER_PUBKEY = "single_server_pubkey"
        const val EXTRA_SINGLE_SERVER_LOAD = "single_server_load"

        private const val CHANNEL_ID = "vpn_stream_checker_runner"
        private const val ALERT_CHANNEL_ID = "vpn_stream_checker_alerts"
        private const val NOTIFICATION_ID = 1042
        private const val ALERT_NOTIFICATION_ID = 1043

        fun startWireGuardBatchIntent(context: Context, config: TestConfig): Intent =
            Intent(context, TestRunnerForegroundService::class.java).apply {
                action = ACTION_START_WIREGUARD_BATCH
                putExtra(EXTRA_VENDOR, config.vendor.name)
                putExtra(EXTRA_M3U_URL, config.m3uUrl)
                putStringArrayListExtra(EXTRA_SELECTED_IDS, ArrayList(config.selectedServerIds))
                putExtra(EXTRA_TEST_ALL_LOCATIONS, config.testAllLocations)
                putExtra(EXTRA_WG_PRIVATE_KEY, config.wireGuardPrivateKey)
                putExtra(EXTRA_WG_ADDRESS, config.interfaceAddress)
                putExtra(EXTRA_WG_DNS, config.interfaceDns)
                putExtra(EXTRA_USER_AGENT, config.userAgent)
                putExtra(EXTRA_CHANNEL_FILTER, config.channelFilter)
                putExtra(EXTRA_STOP_ON_FIRST, config.stopOnFirstWorking)
                putExtra(EXTRA_SMART_ORDER, config.smartTestOrder)
                putExtra(EXTRA_STREAM_SAMPLE_BYTES, config.streamReadTargetBytes)
            }

        fun testCurrentOnlyIntent(context: Context, config: TestConfig): Intent =
            Intent(context, TestRunnerForegroundService::class.java).apply {
                action = ACTION_TEST_CURRENT_ONLY
                putExtra(EXTRA_M3U_URL, config.m3uUrl)
                putExtra(EXTRA_USER_AGENT, config.userAgent)
                putExtra(EXTRA_CHANNEL_FILTER, config.channelFilter)
                putExtra(EXTRA_STREAM_SAMPLE_BYTES, config.streamReadTargetBytes)
            }

        fun connectSingleWireGuardIntent(
            context: Context,
            vendor: VpnVendor,
            privateKey: String,
            interfaceAddress: String,
            interfaceDns: String,
            server: VpnServer
        ): Intent = Intent(context, TestRunnerForegroundService::class.java).apply {
            action = ACTION_CONNECT_SINGLE_WG
            putExtra(EXTRA_VENDOR, vendor.name)
            putExtra(EXTRA_WG_PRIVATE_KEY, privateKey)
            putExtra(EXTRA_WG_ADDRESS, interfaceAddress)
            putExtra(EXTRA_WG_DNS, interfaceDns)
            putExtra(EXTRA_SINGLE_SERVER_ID, server.id)
            putExtra(EXTRA_SINGLE_SERVER_COUNTRY, server.country)
            putExtra(EXTRA_SINGLE_SERVER_COUNTRY_CODE, server.countryCode)
            putExtra(EXTRA_SINGLE_SERVER_CITY, server.city)
            putExtra(EXTRA_SINGLE_SERVER_REGION, server.region)
            putExtra(EXTRA_SINGLE_SERVER_HOST, server.endpointHost)
            putExtra(EXTRA_SINGLE_SERVER_PORT, server.endpointPort)
            putExtra(EXTRA_SINGLE_SERVER_PUBKEY, server.pubKey)
            putExtra(EXTRA_SINGLE_SERVER_LOAD, server.load)
        }

        fun disconnectWireGuardIntent(context: Context): Intent =
            Intent(context, TestRunnerForegroundService::class.java).apply {
                action = ACTION_DISCONNECT_WG
            }

        fun pauseIntent(context: Context): Intent =
            Intent(context, TestRunnerForegroundService::class.java).apply {
                action = ACTION_PAUSE
            }

        fun resumeIntent(context: Context): Intent =
            Intent(context, TestRunnerForegroundService::class.java).apply {
                action = ACTION_RESUME
            }

        fun stopIntent(context: Context): Intent =
            Intent(context, TestRunnerForegroundService::class.java).apply {
                action = ACTION_STOP
            }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeJob: Job? = null
    private var activeJobToken: Long = 0L
    private val pausedState = MutableStateFlow(false)
    private val etaTracker = RunEtaTracker()
    private val streamTester = StreamTester()
    private val ipChecker = ExitIpChecker()
    private val catalog = VpnServerCatalog()
    private val prefs by lazy { PrefsStore(this) }

    private fun recordLastWorkedOutcome(server: VpnServer?, status: TestStatus) {
        if (server == null) return
        val prev = prefs.getLastWorkedServerIds(server.vendor)
        val updated = LastWorkedTracker.applySingleResult(prev, server.id, status)
        prefs.setLastWorkedServerIds(server.vendor, updated)
    }

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> {
                if (activeJob?.isActive == true && !pausedState.value) {
                    pausedState.value = true
                    val snap = TestRunnerRepository.snapshot.value
                    val msg = "Pausing (${snap.currentIndex}/${snap.totalLocations}) after current location..."
                    TestRunnerRepository.setPaused(true, msg)
                    updateNotification(msg)
                }
                return START_NOT_STICKY
            }

            ACTION_RESUME -> {
                if (activeJob?.isActive == true && pausedState.value) {
                    pausedState.value = false
                    val snap = TestRunnerRepository.snapshot.value
                    val msg = "Resuming scan (${snap.currentIndex}/${snap.totalLocations})..."
                    TestRunnerRepository.setPaused(false, msg)
                    updateNotification(msg)
                }
                return START_NOT_STICKY
            }

            ACTION_STOP -> {
                pausedState.value = false
                activeJobToken++
                activeJob?.cancel()
                activeJob = null
                TestRunnerRepository.markFinished("Stopped by user")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_DISCONNECT_WG -> {
                pausedState.value = false
                val myToken = ++activeJobToken
                val prevJob = activeJob
                startForeground(NOTIFICATION_ID, buildNotification("Disconnecting WireGuard VPN..."))
                activeJob = serviceScope.launch {
                    prevJob?.cancelAndJoin()
                    try {
                        WireGuardVpnManager.disconnect(this@TestRunnerForegroundService)
                        TestRunnerRepository.setConnectedWireGuardServer(null)
                        TestRunnerRepository.markFinished("WireGuard VPN disconnected")
                    } finally {
                        if (activeJobToken == myToken) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    }
                }
            }

            ACTION_TEST_CURRENT_ONLY -> {
                pausedState.value = false
                val url = intent.getStringExtra(EXTRA_M3U_URL).orEmpty()
                val ua = intent.getStringExtra(EXTRA_USER_AGENT) ?: TestConfig.AUTO_USER_AGENT
                val filter = intent.getStringExtra(EXTRA_CHANNEL_FILTER).orEmpty()
                val sampleBytes = intent.getIntExtra(
                    EXTRA_STREAM_SAMPLE_BYTES,
                    TestConfig.DEFAULT_STREAM_SAMPLE_BYTES
                )
                startForeground(NOTIFICATION_ID, buildNotification("Testing current connection..."))
                launchCurrentConnectionTest(url, ua, filter, sampleBytes)
            }

            ACTION_CONNECT_SINGLE_WG -> {
                pausedState.value = false
                val vendor = VpnVendor.fromNameOrDefault(intent.getStringExtra(EXTRA_VENDOR))
                val key = intent.getStringExtra(EXTRA_WG_PRIVATE_KEY).orEmpty()
                val addr = intent.getStringExtra(EXTRA_WG_ADDRESS).orEmpty()
                val dns = intent.getStringExtra(EXTRA_WG_DNS).orEmpty()
                val serverId = intent.getStringExtra(EXTRA_SINGLE_SERVER_ID).orEmpty()
                val host = intent.getStringExtra(EXTRA_SINGLE_SERVER_HOST).orEmpty()
                val pubKey = intent.getStringExtra(EXTRA_SINGLE_SERVER_PUBKEY).orEmpty()
                val directServer = if (host.isNotBlank() && pubKey.isNotBlank()) {
                    VpnServer(
                        vendor = vendor,
                        id = serverId.ifBlank { host },
                        country = intent.getStringExtra(EXTRA_SINGLE_SERVER_COUNTRY).orEmpty().ifBlank { vendor.displayName },
                        countryCode = intent.getStringExtra(EXTRA_SINGLE_SERVER_COUNTRY_CODE).orEmpty(),
                        city = intent.getStringExtra(EXTRA_SINGLE_SERVER_CITY).orEmpty(),
                        region = intent.getStringExtra(EXTRA_SINGLE_SERVER_REGION).orEmpty(),
                        endpointHost = host,
                        endpointPort = intent.getIntExtra(EXTRA_SINGLE_SERVER_PORT, vendor.defaultPort),
                        pubKey = pubKey,
                        load = intent.getIntExtra(EXTRA_SINGLE_SERVER_LOAD, 0)
                    )
                } else {
                    null
                }
                val label = directServer?.displayName() ?: serverId
                startForeground(NOTIFICATION_ID, buildNotification("Connecting WireGuard ($label)..."))
                launchSingleWireGuardConnect(vendor, key, addr, dns, serverId, directServer)
            }

            ACTION_START_WIREGUARD_BATCH -> {
                pausedState.value = false
                val vendor = VpnVendor.fromNameOrDefault(intent.getStringExtra(EXTRA_VENDOR))
                val config = TestConfig(
                    vendor = vendor,
                    m3uUrl = intent.getStringExtra(EXTRA_M3U_URL).orEmpty(),
                    selectedServerIds = intent.getStringArrayListExtra(EXTRA_SELECTED_IDS).orEmpty(),
                    testAllLocations = intent.getBooleanExtra(EXTRA_TEST_ALL_LOCATIONS, true),
                    wireGuardPrivateKey = intent.getStringExtra(EXTRA_WG_PRIVATE_KEY).orEmpty(),
                    interfaceAddress = intent.getStringExtra(EXTRA_WG_ADDRESS).orEmpty(),
                    interfaceDns = intent.getStringExtra(EXTRA_WG_DNS).orEmpty(),
                    userAgent = intent.getStringExtra(EXTRA_USER_AGENT) ?: TestConfig.AUTO_USER_AGENT,
                    channelFilter = intent.getStringExtra(EXTRA_CHANNEL_FILTER).orEmpty(),
                    stopOnFirstWorking = intent.getBooleanExtra(EXTRA_STOP_ON_FIRST, false),
                    smartTestOrder = intent.getBooleanExtra(EXTRA_SMART_ORDER, true),
                    streamReadTargetBytes = intent.getIntExtra(
                        EXTRA_STREAM_SAMPLE_BYTES,
                        TestConfig.DEFAULT_STREAM_SAMPLE_BYTES
                    )
                )
                val desc = if (config.testAllLocations) "all ${vendor.displayName} locations" else "${config.selectedServerIds.size} ${vendor.displayName} locations"
                startForeground(NOTIFICATION_ID, buildNotification("Testing $desc via WireGuard..."))
                launchWireGuardBatchTest(config)
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        pausedState.value = false
        activeJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun launchCurrentConnectionTest(
        m3uUrl: String,
        userAgent: String,
        channelFilter: String,
        sampleBytes: Int
    ) {
        val myToken = ++activeJobToken
        val prevJob = activeJob
        streamTester.clearSessionCache()
        activeJob = serviceScope.launch {
            prevJob?.cancelAndJoin()
            try {
                val activeServer = WireGuardVpnManager.activeServer
                val label = when {
                    activeServer != null -> "${activeServer.vendor.displayName}: ${activeServer.displayName()}"
                    ipChecker.isVpnTransportActive(this@TestRunnerForegroundService) ->
                        "Current VPN Connection"
                    else ->
                        "Current Connection (No VPN)"
                }
                TestRunnerRepository.resetForRun(listOf(label), stopOnFirstWorking = true)
                TestRunnerRepository.updateResult(
                    LocationTestResult(location = label, server = activeServer, status = TestStatus.TESTING_STREAM)
                )
                updateNotification("Checking exit IP & testing stream...")
                val exitIp = ipChecker.fetchExitIp()
                TestRunnerRepository.updateStatus("Testing playlist & live stream ($label)...", label, 1)

                val check = streamTester.testM3uAndStream(
                    m3uUrl = m3uUrl,
                    userAgent = userAgent,
                    channelFilter = channelFilter,
                    targetReadBytes = sampleBytes
                )
                val status = when {
                    check.overallPass -> TestStatus.PASS
                    check.playlistOk -> TestStatus.PLAYLIST_ONLY_OK
                    else -> TestStatus.FAIL
                }
                TestRunnerRepository.updateResult(
                    LocationTestResult(
                        location = label,
                        server = activeServer,
                        status = status,
                        exitIp = exitIp,
                        check = check
                    )
                )
                recordLastWorkedOutcome(activeServer, status)
                check.diagnosticTrace?.lines()?.forEach { TestRunnerRepository.log(it) }
                val msg = if (check.overallPass) {
                    "PASSED (${check.streamFormatDetected}, ${check.streamSpeedKbps} kbps, UA: ${check.usedUserAgent})"
                } else {
                    "FAILED: ${check.streamError ?: check.playlistError}"
                }
                TestRunnerRepository.markFinished(msg, if (check.overallPass) label else null)
            } catch (_: CancellationException) {
                if (activeJobToken == myToken) {
                    TestRunnerRepository.markFinished("Test cancelled")
                }
            } catch (e: Exception) {
                if (activeJobToken == myToken) {
                    TestRunnerRepository.markFinished("Error: ${e.message}")
                }
            } finally {
                if (activeJobToken == myToken) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    private fun launchSingleWireGuardConnect(
        vendor: VpnVendor,
        privateKey: String,
        interfaceAddress: String,
        interfaceDns: String,
        serverId: String,
        directServer: VpnServer? = null
    ) {
        val myToken = ++activeJobToken
        val prevJob = activeJob
        activeJob = serviceScope.launch {
            prevJob?.cancelAndJoin()
            try {
                val targetName = directServer?.displayName() ?: serverId
                TestRunnerRepository.updateStatus("Connecting VPN to $targetName...")
                val server = directServer ?: run {
                    val servers = catalog.fetchServers(vendor, this@TestRunnerForegroundService, forceRefresh = false)
                    catalog.findServer(serverId, servers)
                }
                if (server == null) {
                    TestRunnerRepository.markFinished("No ${vendor.displayName} server matched '$serverId'")
                    return@launch
                }
                val label = "${vendor.displayName}: ${server.displayName()}"
                TestRunnerRepository.updateStatus("Establishing WireGuard tunnel ($label)...")
                val connectRes = WireGuardVpnManager.connect(
                    context = this@TestRunnerForegroundService,
                    fallbackPrivateKey = privateKey,
                    fallbackAddress = interfaceAddress,
                    fallbackDns = interfaceDns,
                    server = server,
                    isFirstInRun = true
                )
                if (connectRes.isFailure) {
                    TestRunnerRepository.setConnectedWireGuardServer(null)
                    TestRunnerRepository.markFinished(
                        "WireGuard connect failed: ${connectRes.exceptionOrNull()?.message}"
                    )
                    return@launch
                }
                TestRunnerRepository.setConnectedWireGuardServer(label)
                TestRunnerRepository.updateStatus("Connected to $label — checking exit IP...")
                ipChecker.evictConnections()
                val ip = waitForTunnelExitIp(previousIp = null, timeoutMs = 8_000L)
                TestRunnerRepository.markFinished(
                    "Connected to $label" + (ip?.let { " (${it.shortLabel()})" } ?: "")
                )
            } catch (_: CancellationException) {
                if (activeJobToken == myToken) {
                    TestRunnerRepository.markFinished("VPN connection cancelled")
                }
            } catch (e: Exception) {
                if (activeJobToken == myToken) {
                    TestRunnerRepository.setConnectedWireGuardServer(null)
                    TestRunnerRepository.markFinished("Connect error: ${e.message}")
                }
            } finally {
                if (activeJobToken == myToken) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    private fun launchWireGuardBatchTest(config: TestConfig) {
        val myToken = ++activeJobToken
        val prevJob = activeJob
        streamTester.clearSessionCache()
        activeJob = serviceScope.launch {
            prevJob?.cancelAndJoin()
            val vendor = config.vendor
            TestRunnerRepository.updateStatus("Updating live ${vendor.displayName} server list...")

            val allServers: List<VpnServer> = try {
                catalog.fetchServers(vendor, this@TestRunnerForegroundService, forceRefresh = vendor.hasLiveApi)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (activeJobToken == myToken) {
                    TestRunnerRepository.markFinished("Could not fetch ${vendor.displayName} servers: ${e.message}")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return@launch
            }

            val rawTargetServers: List<VpnServer> = if (config.testAllLocations || config.selectedServerIds.isEmpty()) {
                allServers
            } else {
                val idSet = config.selectedServerIds.map { it.lowercase() }.toSet()
                allServers.filter { idSet.contains(it.id.lowercase()) || idSet.contains(it.endpointHost.lowercase()) }
            }

            if (rawTargetServers.isEmpty()) {
                if (activeJobToken == myToken) {
                    TestRunnerRepository.markFinished("No ${vendor.displayName} servers available to test.")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return@launch
            }

            // Quick initial exit IP lookup gives both previousIp and approximate user location for Smart Order
            val initialIpInfo = withTimeoutOrNull(1_600L) {
                async(Dispatchers.IO) { ipChecker.fetchExitIp() }.await()
            }
            var previousIp: String? = initialIpInfo?.ip
            val userLocationHint = listOfNotNull(
                initialIpInfo?.city?.takeIf { it.isNotBlank() },
                initialIpInfo?.country?.takeIf { it.isNotBlank() },
                Locale.getDefault().country.takeIf { it.length == 2 }
            ).joinToString(" ")
            val userPoint = if (userLocationHint.isNotBlank()) {
                GeoLocationLookup.resolveCoordinates(null, userLocationHint)
            } else {
                null
            }

            val lastWorkedIds = prefs.getLastWorkedServerIds(vendor)
            val targetServers = SmartServerOrderer.orderServers(
                servers = rawTargetServers,
                lastWorkedIds = lastWorkedIds,
                smartOrderEnabled = config.smartTestOrder,
                userPoint = userPoint
            )

            etaTracker.reset()
            pausedState.value = false
            TestRunnerRepository.resetForServerRun(
                servers = targetServers,
                stopOnFirstWorking = config.stopOnFirstWorking
            )
            val lastWorkedInRun = targetServers.count { srv ->
                lastWorkedIds.any { it.equals(srv.id, ignoreCase = true) }
            }
            val orderNote = if (config.smartTestOrder) {
                "Smart order ON ($lastWorkedInRun last-worked first, then nearby low-load)"
            } else {
                "Alphabetical order"
            }
            TestRunnerRepository.log(
                "${vendor.displayName} catalog ready: ${allServers.size} total; testing ${targetServers.size} location(s) • $orderNote"
            )

            // Pre-resolve the first server hostname right away
            targetServers.firstOrNull()?.let { firstSrv ->
                async(Dispatchers.IO) { WireGuardVpnManager.prefetchHostDns(firstSrv.endpointHost) }.await()
            }
            ipChecker.evictConnections()

            var firstWorking: String? = null
            var hasCachedChannels = false

            try {
                for ((index, server) in targetServers.withIndex()) {
                    if (!isActive) break

                    // Clean pause boundary before starting each location
                    if (pausedState.value) {
                        val pauseMsg = "Paused ($index/${targetServers.size}) — press Resume to continue"
                        TestRunnerRepository.setPaused(true, pauseMsg)
                        updateNotification(pauseMsg)
                        pausedState.first { !it }
                        if (!isActive) break
                        TestRunnerRepository.setPaused(false, "Resuming (${index + 1}/${targetServers.size})...")
                    }

                    val locStartMs = SystemClock.elapsedRealtime()
                    val stepLabel = "${index + 1}/${targetServers.size}"
                    val displayLoc = server.displayName()
                    val etaSuffix = RunEtaTracker.formatEtaShort(TestRunnerRepository.snapshot.value.etaRemainingMs)
                        .takeIf { it.isNotBlank() }?.let { " • $it" } ?: ""

                    try {
                        TestRunnerRepository.updateStatus(
                            message = "[$stepLabel] Connecting ${vendor.displayName} -> $displayLoc...",
                            currentLocation = displayLoc,
                            currentIndex = index + 1
                        )
                        TestRunnerRepository.updateResult(
                            LocationTestResult(
                                location = displayLoc,
                                server = server,
                                status = TestStatus.CONNECTING_VPN
                            )
                        )
                        updateNotification("[$stepLabel] Connecting to $displayLoc$etaSuffix")

                        val connRes = WireGuardVpnManager.connect(
                            context = this@TestRunnerForegroundService,
                            fallbackPrivateKey = config.wireGuardPrivateKey,
                            fallbackAddress = config.interfaceAddress,
                            fallbackDns = config.interfaceDns,
                            server = server,
                            isFirstInRun = (index == 0)
                        )
                        if (connRes.isFailure) {
                            val err = connRes.exceptionOrNull()?.message ?: "WireGuard tunnel error"
                            TestRunnerRepository.updateResult(
                                LocationTestResult(
                                    location = displayLoc,
                                    server = server,
                                    status = TestStatus.VPN_ERROR,
                                    note = err
                                )
                            )
                            recordLastWorkedOutcome(server, TestStatus.VPN_ERROR)
                            TestRunnerRepository.log("[$stepLabel] $displayLoc WG error: $err")
                            continue
                        }

                        TestRunnerRepository.setConnectedWireGuardServer("${vendor.displayName}: $displayLoc")
                        ipChecker.evictConnections()

                        // Pre-resolve the NEXT server hostname in background while testing this location
                        val nextServer = targetServers.getOrNull(index + 1)
                        val nextDnsJob = if (nextServer != null) {
                            async(Dispatchers.IO) { WireGuardVpnManager.prefetchHostDns(nextServer.endpointHost) }
                        } else {
                            null
                        }

                        val handshakeActive = WireGuardVpnManager.getRxBytes(this@TestRunnerForegroundService) > 0L
                        var exitIp: ExitIpInfo? = null
                        var exitIpDeferred: kotlinx.coroutines.Deferred<ExitIpInfo?>? = null

                        if (handshakeActive) {
                            // Handshake is already verified! Brief route settle, then fetch Exit IP in parallel with stream test
                            delay(if (index == 0) 280L else 120L)
                            if (config.postConnectDelaySec > 0) delay(config.postConnectDelaySec * 1000L)
                            exitIpDeferred = async(Dispatchers.IO) {
                                fetchTunnelExitIpFast(previousIp = previousIp, maxWaitMs = 3_200L)
                            }
                        } else {
                            // Handshake wasn't observed yet — verify tunnel connectivity quickly before declaring VPN_ERROR
                            val exitIpTimeout = if (index == 0) 7_000L else 4_500L
                            exitIp = waitForTunnelExitIp(previousIp = previousIp, timeoutMs = exitIpTimeout)
                            val rxAfterWait = WireGuardVpnManager.getRxBytes(this@TestRunnerForegroundService) > 0L
                            if (exitIp == null && !rxAfterWait) {
                                nextDnsJob?.cancel()
                                val tx = WireGuardVpnManager.getTxBytes(this@TestRunnerForegroundService)
                                val rx = WireGuardVpnManager.getRxBytes(this@TestRunnerForegroundService)
                                TestRunnerRepository.updateResult(
                                    LocationTestResult(
                                        location = displayLoc,
                                        server = server,
                                        status = TestStatus.VPN_ERROR,
                                        note = "WireGuard handshake failed (tx=${tx}B, rx=${rx}B) — verify your ${vendor.displayName} key & address"
                                    )
                                )
                                recordLastWorkedOutcome(server, TestStatus.VPN_ERROR)
                                TestRunnerRepository.log("[$stepLabel] $displayLoc handshake failed (tx=${tx}B, rx=${rx}B)")
                                continue
                            }
                            if (config.postConnectDelaySec > 0) delay(config.postConnectDelaySec * 1000L)
                        }

                        TestRunnerRepository.updateStatus(
                            message = "[$stepLabel] Testing stream via $displayLoc" +
                                (exitIp?.let { " (${it.shortLabel()})" } ?: "") + "...",
                            currentLocation = displayLoc,
                            currentIndex = index + 1
                        )
                        TestRunnerRepository.updateResult(
                            LocationTestResult(
                                location = displayLoc,
                                server = server,
                                status = TestStatus.TESTING_STREAM,
                                exitIp = exitIp
                            )
                        )
                        updateNotification("[$stepLabel] Testing $displayLoc$etaSuffix")

                        val check = streamTester.testM3uAndStream(
                            m3uUrl = config.m3uUrl,
                            userAgent = config.userAgent,
                            channelFilter = config.channelFilter,
                            maxSampleChannels = config.maxSampleChannels,
                            targetReadBytes = config.streamReadTargetBytes,
                            reuseCachedChannels = hasCachedChannels
                        )
                        if (exitIpDeferred != null) {
                            exitIp = withTimeoutOrNull(1_100L) { exitIpDeferred.await() }
                            exitIpDeferred.cancel()
                        }
                        nextDnsJob?.cancel()

                        if (exitIp != null) previousIp = exitIp.ip
                        if (check.playlistOk && check.channelsFound > 0) {
                            hasCachedChannels = true
                        }
                        check.diagnosticTrace?.lines()?.forEach { TestRunnerRepository.log("[$displayLoc] $it") }

                        val finalStatus = when {
                            check.overallPass -> TestStatus.PASS
                            check.playlistOk -> TestStatus.PLAYLIST_ONLY_OK
                            else -> TestStatus.FAIL
                        }

                        TestRunnerRepository.updateResult(
                            LocationTestResult(
                                location = displayLoc,
                                server = server,
                                status = finalStatus,
                                exitIp = exitIp,
                                check = check
                            )
                        )
                        recordLastWorkedOutcome(server, finalStatus)

                        if (check.overallPass) {
                            if (firstWorking == null) firstWorking = displayLoc
                            val okLine = "$displayLoc WORKS (${check.streamFormatDetected}, ${check.streamTtfbMs}ms, ${check.streamSpeedKbps} kbps)"
                            TestRunnerRepository.log("[$stepLabel] PASS: $okLine")
                            if (config.stopOnFirstWorking) {
                                postResultAlert("Working VPN Server Found!", okLine)
                                TestRunnerRepository.markFinished(
                                    message = "Working location found: $displayLoc (VPN kept connected!)",
                                    workingLocation = displayLoc
                                )
                                return@launch
                            }
                        } else {
                            val reason = check.streamError ?: check.playlistError ?: "Unknown error"
                            TestRunnerRepository.log("[$stepLabel] FAIL: $displayLoc — $reason")
                        }
                    } finally {
                        if (isActive) {
                            val elapsedMs = SystemClock.elapsedRealtime() - locStartMs
                            etaTracker.recordLocationDurationMs(elapsedMs)
                            val remaining = targetServers.size - (index + 1)
                            TestRunnerRepository.updateEta(etaTracker.estimateRemainingMs(remaining))
                        }
                    }

                    if (index < targetServers.lastIndex && !pausedState.value) {
                        val settleMs = if (config.cooldownBetweenLocationsSec > 0) {
                            config.cooldownBetweenLocationsSec * 1000L
                        } else {
                            120L
                        }
                        delay(settleMs)
                    }
                }

                WireGuardVpnManager.disconnect(this@TestRunnerForegroundService)
                TestRunnerRepository.setConnectedWireGuardServer(null)

                val passCount = TestRunnerRepository.snapshot.value.results.count { it.status == TestStatus.PASS }
                val summary = if (firstWorking != null) {
                    "Finished (${vendor.displayName}): $passCount working out of ${targetServers.size} locations"
                } else {
                    "Finished (${vendor.displayName}): 0 working out of ${targetServers.size} locations. Tap HTTP Trace or View Full Logs."
                }
                postResultAlert("VPN Stream Check Complete", summary)
                TestRunnerRepository.markFinished(summary, firstWorking)
            } catch (_: CancellationException) {
                if (activeJobToken == myToken) {
                    WireGuardVpnManager.disconnect(this@TestRunnerForegroundService)
                    TestRunnerRepository.setConnectedWireGuardServer(null)
                    TestRunnerRepository.markFinished("Test stopped")
                }
            } catch (e: Exception) {
                if (activeJobToken == myToken) {
                    WireGuardVpnManager.disconnect(this@TestRunnerForegroundService)
                    TestRunnerRepository.setConnectedWireGuardServer(null)
                    TestRunnerRepository.markFinished("Runner error: ${e.message}")
                }
            } finally {
                if (activeJobToken == myToken) {
                    pausedState.value = false
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    private suspend fun fetchTunnelExitIpFast(previousIp: String?, maxWaitMs: Long): ExitIpInfo? {
        val deadline = System.currentTimeMillis() + maxWaitMs
        var lastIp: ExitIpInfo? = null
        while (System.currentTimeMillis() < deadline) {
            ipChecker.evictConnections()
            val info = ipChecker.fetchExitIp()
            if (info != null) {
                lastIp = info
                if (previousIp == null || info.ip != previousIp) return info
            }
            delay(250L)
        }
        return lastIp
    }

    private suspend fun waitForTunnelExitIp(previousIp: String?, timeoutMs: Long): ExitIpInfo? {
        delay(220L)
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastIp: ExitIpInfo? = null
        while (System.currentTimeMillis() < deadline) {
            ipChecker.evictConnections()
            val info = ipChecker.fetchExitIp()
            if (info != null) {
                lastIp = info
                if (previousIp == null || info.ip != previousIp) return info
            }
            delay(400L)
        }
        return lastIp
    }

    private fun ensureNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "VPN Stream Checker Runner",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
            nm.createNotificationChannel(
                NotificationChannel(
                    ALERT_CHANNEL_ID,
                    "Stream Test Results",
                    NotificationManager.IMPORTANCE_HIGH
                )
            )
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val isPaused = pausedState.value
        val pauseResumePending = PendingIntent.getService(
            this,
            3,
            if (isPaused) resumeIntent(this) else pauseIntent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val pauseResumeLabel = if (isPaused) "Resume" else "Pause"
        val pauseResumeIcon = if (isPaused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("VPN Stream Checker")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(pauseResumeIcon, pauseResumeLabel, pauseResumePending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun postResultAlert(title: String, text: String) {
        val openIntent = PendingIntent.getActivity(
            this,
            2,
            Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        getSystemService(NotificationManager::class.java).notify(ALERT_NOTIFICATION_ID, notif)
    }
}
