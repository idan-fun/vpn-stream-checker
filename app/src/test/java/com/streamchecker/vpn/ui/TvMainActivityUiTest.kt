package com.streamchecker.vpn.ui

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.button.MaterialButton
import com.streamchecker.vpn.MainActivity
import com.streamchecker.vpn.R
import com.streamchecker.vpn.model.ExitIpInfo
import com.streamchecker.vpn.model.LocationTestResult
import com.streamchecker.vpn.model.StreamCheckResult
import com.streamchecker.vpn.model.TestStatus
import com.streamchecker.vpn.model.VpnServer
import com.streamchecker.vpn.model.VpnVendor
import com.streamchecker.vpn.runner.TestRunnerForegroundService
import com.streamchecker.vpn.runner.TestRunnerRepository
import com.streamchecker.vpn.storage.PrefsStore
import com.streamchecker.vpn.vpn.VpnServerCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowToast
import org.robolectric.shadows.ShadowVpnService

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvMainActivityUiTest {

    private lateinit var app: Application
    private lateinit var prefs: PrefsStore

    private val dummyPrivateKey = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
    private val dummyPubKey = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB="
    private val dummyUrl = "https://example.com/playlist.m3u"

    @Before
    fun setUp() {
        MainActivity.autoRefreshCatalogOnStart = false
        ShadowVpnService.setPrepareResult(null)
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        prefs = PrefsStore(app)
        prefs.selectedVendor = VpnVendor.SURFSHARK
        prefs.m3uUrl = dummyUrl
        prefs.setPrivateKey(VpnVendor.SURFSHARK, dummyPrivateKey)
        prefs.setSelectAllLocations(VpnVendor.SURFSHARK, true)
        prefs.setSelectedServerIds(VpnVendor.SURFSHARK, emptySet())
        prefs.setLastWorkedServerIds(VpnVendor.SURFSHARK, setOf("de-fra.prod.surfshark.com"))

        TestRunnerRepository.resetForServerRun(emptyList())
        TestRunnerRepository.setConnectedWireGuardServer(null)
        TestRunnerRepository.markFinished("Ready")
        ShadowToast.reset()
        ShadowAlertDialog.reset()
    }

    private fun popStartedService(activity: MainActivity): Intent? =
        shadowOf(activity).nextStartedService ?: shadowOf(app).nextStartedService

    private fun passingCheck(
        ttfbMs: Long,
        speedKbps: Int,
        bytesRead: Int = 131072,
        channel: String = "Sports 4K",
        ua: String = "TiviMate/4.7.0",
        trace: String? = null
    ) = StreamCheckResult(
        playlistOk = true,
        playlistHttpCode = 200,
        playlistLatencyMs = 80L,
        channelsFound = 85,
        playlistError = null,
        streamOk = true,
        testedChannelName = channel,
        streamHttpCode = 200,
        streamContentType = "video/mp2t",
        streamTtfbMs = ttfbMs,
        streamBytesRead = bytesRead,
        streamSpeedKbps = speedKbps,
        streamFormatDetected = "MPEG-TS",
        streamError = null,
        usedUserAgent = ua,
        diagnosticTrace = trace
    )

    private fun sampleServers(count: Int = 6): List<VpnServer> {
        val base = listOf(
            VpnServer(VpnVendor.SURFSHARK, "de-fra.prod.surfshark.com", "Germany", "DE", "Frankfurt", "Europe", "de-fra.prod.surfshark.com", 51820, dummyPubKey, 22, latitude = 50.11, longitude = 8.68),
            VpnServer(VpnVendor.SURFSHARK, "nl-ams.prod.surfshark.com", "Netherlands", "NL", "Amsterdam", "Europe", "nl-ams.prod.surfshark.com", 51820, dummyPubKey, 12, latitude = 52.37, longitude = 4.89),
            VpnServer(VpnVendor.SURFSHARK, "us-nyc.prod.surfshark.com", "United States", "US", "New York", "Americas", "us-nyc.prod.surfshark.com", 51820, dummyPubKey, 65, latitude = 40.71, longitude = -74.0),
            VpnServer(VpnVendor.SURFSHARK, "jp-tok.prod.surfshark.com", "Japan", "JP", "Tokyo", "Asia-Pacific", "jp-tok.prod.surfshark.com", 51820, dummyPubKey, 35, latitude = 35.68, longitude = 139.69),
            VpnServer(VpnVendor.SURFSHARK, "il-tlv.prod.surfshark.com", "Israel", "IL", "Tel Aviv", "Middle East & Africa", "il-tlv.prod.surfshark.com", 51820, dummyPubKey, 18, latitude = 32.08, longitude = 34.78),
            VpnServer(VpnVendor.SURFSHARK, "de-ber.prod.surfshark.com", "Germany", "DE", "Berlin", "Europe", "de-ber.prod.surfshark.com", 51820, dummyPubKey, 48, latitude = 52.52, longitude = 13.40)
        )
        if (count <= base.size) return base.take(count)
        return buildList {
            addAll(base)
            for (i in base.size until count) {
                val id = "eu-node-$i.prod.surfshark.com"
                add(
                    VpnServer(
                        vendor = VpnVendor.SURFSHARK,
                        id = id,
                        country = "Country $i",
                        countryCode = "DE",
                        city = "City $i",
                        region = "Europe",
                        endpointHost = id,
                        endpointPort = 51820,
                        pubKey = dummyPubKey,
                        load = (10 + (i * 7) % 85),
                        latitude = 45.0 + (i % 15),
                        longitude = 5.0 + (i % 20)
                    )
                )
            }
        }
    }

    private fun seedCatalog(servers: List<VpnServer>) {
        val json = VpnServerCatalog().serializeCompactServers(servers)
        prefs.setCachedCatalogJson(VpnVendor.SURFSHARK, json, System.currentTimeMillis())
    }

    private fun launchTvActivity(): MainActivity {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        layoutAtTvViewport(activity)
        flushMainLooper()
        return activity
    }

    private fun layoutAtTvViewport(activity: MainActivity) {
        val width = 1920
        val height = 1080
        val root = activity.findViewById<View>(R.id.rootOuter)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, width, height)
    }

    private fun flushMainLooper() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun tvSingleScreenViewportNeverStretchesEvenWith100Locations() {
        val servers = sampleServers(100)
        seedCatalog(servers)
        TestRunnerRepository.resetForServerRun(servers)
        servers.take(12).forEachIndexed { idx, srv ->
            TestRunnerRepository.updateResult(
                LocationTestResult(
                    location = srv.displayName(),
                    server = srv,
                    status = TestStatus.PASS,
                    exitIp = ExitIpInfo("198.51.100.${idx + 1}", srv.country, srv.city),
                    check = passingCheck(ttfbMs = 140L + idx * 25L, speedKbps = 6_000 + idx * 500)
                )
            )
        }
        TestRunnerRepository.markFinished("Finished: 12 working out of 100 locations")

        val activity = launchTvActivity()
        layoutAtTvViewport(activity)
        flushMainLooper()

        val rootOuter = activity.findViewById<View>(R.id.rootOuter)
        val rootScroll = activity.findViewById<View>(R.id.rootScroll)
        val tvDashboardRoot = activity.findViewById<View>(R.id.tvDashboard)
        val worldMap = activity.findViewById<View>(R.id.worldMapView)
        val cardCombined = activity.findViewById<View>(R.id.cardTvCombinedLocations)
        val rv = activity.findViewById<RecyclerView>(R.id.rvTvCombinedLocations)

        assertEquals("Phone NestedScrollView must be GONE on TV", View.GONE, rootScroll.visibility)
        assertEquals("TV dashboard root must be VISIBLE", View.VISIBLE, tvDashboardRoot.visibility)

        assertEquals(1080, rootOuter.height)
        assertTrue("tvDashboardRoot must not exceed 1080px (was ${tvDashboardRoot.bottom})", tvDashboardRoot.bottom <= 1080)
        assertTrue("Locations card must stay inside viewport (height=${cardCombined.height})", cardCombined.height in 200..900)
        assertTrue("RecyclerView must have all 100+ entries", (rv.adapter?.itemCount ?: 0) >= 101)
        assertTrue("RecyclerView height must stay strictly bounded inside card (was ${rv.height})", rv.height in 120..820)
        assertTrue("WorldMapView must be visible and wider than tall", worldMap.width > worldMap.height && worldMap.height > 150)
    }

    @Test
    fun tvLocationsGridRendersTwoPerRowWithFullWidthDivider() {
        val servers = sampleServers(6)
        seedCatalog(servers)
        TestRunnerRepository.resetForServerRun(servers)
        TestRunnerRepository.updateResult(
            LocationTestResult(
                location = servers[0].displayName(),
                server = servers[0],
                status = TestStatus.PASS,
                check = passingCheck(ttfbMs = 150L, speedKbps = 9_000)
            )
        )
        TestRunnerRepository.updateResult(
            LocationTestResult(
                location = servers[1].displayName(),
                server = servers[1],
                status = TestStatus.PASS,
                check = passingCheck(ttfbMs = 210L, speedKbps = 5_000)
            )
        )
        TestRunnerRepository.markFinished("Finished")

        val activity = launchTvActivity()
        layoutAtTvViewport(activity)
        flushMainLooper()

        val rv = activity.findViewById<RecyclerView>(R.id.rvTvCombinedLocations)
        val lm = rv.layoutManager as GridLayoutManager
        val adapter = rv.adapter as TvLocationsCardAdapter

        assertEquals(2, lm.spanCount)
        assertEquals(7, adapter.itemCount)
        assertEquals(1, lm.spanSizeLookup.getSpanSize(0))
        assertEquals(1, lm.spanSizeLookup.getSpanSize(1))
        assertEquals(TvLocationsCardAdapter.VIEW_TYPE_DIVIDER, adapter.getItemViewType(2))
        assertEquals(2, lm.spanSizeLookup.getSpanSize(2))
        assertEquals(1, lm.spanSizeLookup.getSpanSize(3))

        val footer = activity.findViewById<TextView>(R.id.tvTvCombinedOverflow).text.toString()
        assertTrue(
            "When all 6 items fit on screen, footer should show click hint (got: $footer)",
            footer.contains("Click any flag") || footer.contains("of 6")
        )
    }

    @Test
    fun tvLocationPanelConnectButtonStartsSingleWireGuardServiceWithExactServer() {
        val servers = sampleServers(4)
        seedCatalog(servers)
        TestRunnerRepository.resetForServerRun(servers)
        val frankfurt = servers[0]
        TestRunnerRepository.updateResult(
            LocationTestResult(
                location = frankfurt.displayName(),
                server = frankfurt,
                status = TestStatus.PASS,
                exitIp = ExitIpInfo("203.0.113.42", "Germany", "Frankfurt"),
                check = passingCheck(
                    ttfbMs = 120L,
                    speedKbps = 18_500,
                    bytesRead = 262144,
                    trace = "GET /get.php -> 200 OK\nGET /live/1.ts -> 200 OK"
                )
            )
        )
        TestRunnerRepository.markFinished("Finished")

        val activity = launchTvActivity()
        layoutAtTvViewport(activity)
        flushMainLooper()

        val rv = activity.findViewById<RecyclerView>(R.id.rvTvCombinedLocations)
        val firstCard = rv.findViewHolderForAdapterPosition(0)!!.itemView
        firstCard.performClick()
        flushMainLooper()

        val dialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue("Location Details dialog must be showing", dialog.isShowing)

        val bodyText = dialog.findViewById<TextView>(R.id.tvLocationDetailsBody)!!.text.toString()
        assertTrue("Details must include Exit IP", bodyText.contains("203.0.113.42"))
        assertTrue("Details must include 4K quality badge", bodyText.contains("4K"))
        assertTrue("Details must include Load %", bodyText.contains("Load 22%"))

        val btnConnect = dialog.findViewById<MaterialButton>(R.id.btnLocDialogConnect)!!
        val btnTrace = dialog.findViewById<MaterialButton>(R.id.btnLocDialogTrace)!!
        val btnClose = dialog.findViewById<MaterialButton>(R.id.btnLocDialogClose)!!

        assertEquals(View.VISIBLE, btnConnect.visibility)
        assertEquals("Connect VPN Here", btnConnect.text.toString())
        assertEquals(View.VISIBLE, btnTrace.visibility)
        assertEquals("HTTP Trace", btnTrace.text.toString())
        assertEquals(View.VISIBLE, btnClose.visibility)
        assertTrue("Connect button must be focusable on TV", btnConnect.isFocusable)
        assertEquals("D-pad Left from Connect must go to HTTP Trace", btnTrace.id, btnConnect.nextFocusLeftId)
        assertEquals("D-pad Left from HTTP Trace must go to Close", btnClose.id, btnTrace.nextFocusLeftId)
        assertEquals("D-pad Right from Close must go to HTTP Trace", btnTrace.id, btnClose.nextFocusRightId)
        assertEquals("D-pad Right from HTTP Trace must go to Connect", btnConnect.id, btnTrace.nextFocusRightId)

        btnConnect.performClick()
        flushMainLooper()

        assertFalse("Dialog must dismiss after clicking Connect VPN Here", dialog.isShowing)
        assertTrue(
            "Toast should confirm connecting",
            ShadowToast.getTextOfLatestToast()?.contains("Connecting VPN") == true
        )

        val startedIntent: Intent? = popStartedService(activity)
        assertNotNull("TestRunnerForegroundService must be started", startedIntent)
        assertEquals(TestRunnerForegroundService.ACTION_CONNECT_SINGLE_WG, startedIntent!!.action)
        assertEquals(frankfurt.id, startedIntent.getStringExtra(TestRunnerForegroundService.EXTRA_SINGLE_SERVER_ID))
        assertEquals(frankfurt.endpointHost, startedIntent.getStringExtra(TestRunnerForegroundService.EXTRA_SINGLE_SERVER_HOST))
        assertEquals(frankfurt.pubKey, startedIntent.getStringExtra(TestRunnerForegroundService.EXTRA_SINGLE_SERVER_PUBKEY))
        assertEquals(dummyPrivateKey, startedIntent.getStringExtra(TestRunnerForegroundService.EXTRA_WG_PRIVATE_KEY))
    }

    @Test
    fun tvLocationPanelHttpTraceAndCloseButtonsWork() {
        val servers = sampleServers(2)
        seedCatalog(servers)
        TestRunnerRepository.resetForServerRun(servers)
        TestRunnerRepository.updateResult(
            LocationTestResult(
                location = servers[0].displayName(),
                server = servers[0],
                status = TestStatus.PASS,
                check = passingCheck(ttfbMs = 180L, speedKbps = 6_000, trace = "TRACE_MARKER_OK_200")
            )
        )
        TestRunnerRepository.markFinished("Finished")

        val activity = launchTvActivity()
        layoutAtTvViewport(activity)
        flushMainLooper()

        val rv = activity.findViewById<RecyclerView>(R.id.rvTvCombinedLocations)
        rv.findViewHolderForAdapterPosition(0)!!.itemView.performClick()
        flushMainLooper()

        val locDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        val btnTrace = locDialog.findViewById<MaterialButton>(R.id.btnLocDialogTrace)!!
        btnTrace.performClick()
        flushMainLooper()

        assertFalse("Location dialog should dismiss when opening HTTP Trace", locDialog.isShowing)
        val traceDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue("HTTP Trace dialog must open", traceDialog.isShowing)
        val traceMsg = traceDialog.findViewById<TextView>(android.R.id.message)!!.text.toString()
        assertTrue("HTTP Trace dialog must show diagnostic trace", traceMsg.contains("TRACE_MARKER_OK_200"))
        assertEquals("Close", traceDialog.getButton(AlertDialog.BUTTON_NEUTRAL).text.toString())
        traceDialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        flushMainLooper()
        assertFalse("HTTP Trace dialog must close on Close button", traceDialog.isShowing)

        rv.findViewHolderForAdapterPosition(0)!!.itemView.performClick()
        flushMainLooper()
        val locDialog2 = ShadowAlertDialog.getLatestDialog() as AlertDialog
        locDialog2.findViewById<MaterialButton>(R.id.btnLocDialogClose)!!.performClick()
        flushMainLooper()
        assertFalse("Location dialog must dismiss on Close button", locDialog2.isShowing)
    }

    @Test
    fun tvSortButtonsReorderWorkingLocationsAccurately() {
        val servers = sampleServers(3)
        seedCatalog(servers)
        TestRunnerRepository.resetForServerRun(servers)
        TestRunnerRepository.updateResult(
            LocationTestResult(
                servers[0].displayName(), servers[0], TestStatus.PASS,
                check = passingCheck(ttfbMs = 80L, speedKbps = 4_000)
            )
        )
        TestRunnerRepository.updateResult(
            LocationTestResult(
                servers[1].displayName(), servers[1], TestStatus.PASS,
                check = passingCheck(ttfbMs = 220L, speedKbps = 6_000)
            )
        )
        TestRunnerRepository.updateResult(
            LocationTestResult(
                servers[2].displayName(), servers[2], TestStatus.PASS,
                check = passingCheck(ttfbMs = 450L, speedKbps = 25_000)
            )
        )
        TestRunnerRepository.markFinished("Finished")

        val activity = launchTvActivity()
        val rv = activity.findViewById<RecyclerView>(R.id.rvTvCombinedLocations)
        val adapter = rv.adapter as TvLocationsCardAdapter

        activity.findViewById<MaterialButton>(R.id.btnTvSortLatency).performClick()
        flushMainLooper()
        assertEquals(servers[0].id, (adapter.currentList[0] as TvLocationCardEntry.Working).id)

        activity.findViewById<MaterialButton>(R.id.btnTvSortSpeed).performClick()
        flushMainLooper()
        assertEquals(servers[2].id, (adapter.currentList[0] as TvLocationCardEntry.Working).id)

        activity.findViewById<MaterialButton>(R.id.btnTvSortLoad).performClick()
        flushMainLooper()
        assertEquals(servers[1].id, (adapter.currentList[0] as TvLocationCardEntry.Working).id)

        activity.findViewById<MaterialButton>(R.id.btnTvSortBest).performClick()
        flushMainLooper()
        assertTrue(adapter.currentList[0] is TvLocationCardEntry.Working)
    }

    @Test
    fun tvQuickFilterButtonsUpdateSelectionCount() {
        val servers = sampleServers(6)
        seedCatalog(servers)
        val activity = launchTvActivity()
        val summary = activity.findViewById<TextView>(R.id.tvTvConfigSummary)

        activity.findViewById<MaterialButton>(R.id.btnTvFilterEurope).performClick()
        flushMainLooper()
        assertTrue("Expected 3 Europe servers, got: ${summary.text}", summary.text.toString().contains("3 / 6"))

        activity.findViewById<MaterialButton>(R.id.btnTvFilterAmericas).performClick()
        flushMainLooper()
        assertTrue("Expected 1 Americas server, got: ${summary.text}", summary.text.toString().contains("1 / 6"))

        activity.findViewById<MaterialButton>(R.id.btnTvFilterOnePerCountry).performClick()
        flushMainLooper()
        assertTrue("Expected 5 unique-country servers, got: ${summary.text}", summary.text.toString().contains("5 / 6"))

        activity.findViewById<MaterialButton>(R.id.btnTvFilterLastWorked).performClick()
        flushMainLooper()
        assertTrue("Expected 1 Last Worked server, got: ${summary.text}", summary.text.toString().contains("1 / 6"))

        activity.findViewById<MaterialButton>(R.id.btnTvFilterAll).performClick()
        flushMainLooper()
        assertTrue("Expected 6 / 6 servers, got: ${summary.text}", summary.text.toString().contains("6 / 6"))
    }

    @Test
    fun tvRunningPausedAndConnectedStatesToggleActionButtonsCleanly() {
        val servers = sampleServers(4)
        seedCatalog(servers)
        val activity = launchTvActivity()

        val btnStartStop = activity.findViewById<MaterialButton>(R.id.btnTvStartStop)
        val btnPauseResume = activity.findViewById<MaterialButton>(R.id.btnTvPauseResume)
        val btnTestCurrent = activity.findViewById<MaterialButton>(R.id.btnTvTestCurrent)
        val btnDisconnect = activity.findViewById<MaterialButton>(R.id.btnTvDisconnect)
        val tvEta = activity.findViewById<TextView>(R.id.tvTvRunnerEta)

        assertTrue(btnStartStop.text.toString().startsWith("Start Test"))
        assertEquals(View.GONE, btnPauseResume.visibility)
        assertEquals(View.VISIBLE, btnTestCurrent.visibility)
        assertEquals(View.GONE, btnDisconnect.visibility)

        TestRunnerRepository.resetForServerRun(servers)
        TestRunnerRepository.updateStatus("Testing Germany...", servers[0].displayName(), 1)
        TestRunnerRepository.updateEta(45_000L)
        flushMainLooper()

        assertTrue(btnStartStop.text.toString().contains("Stop"))
        assertEquals(View.VISIBLE, btnPauseResume.visibility)
        assertEquals("Pause", btnPauseResume.text.toString())
        assertEquals("Test Current should hide while running to avoid crowding", View.GONE, btnTestCurrent.visibility)
        assertEquals(View.VISIBLE, tvEta.visibility)
        assertTrue(tvEta.text.toString().contains("45s"))

        btnPauseResume.performClick()
        flushMainLooper()
        assertEquals(TestRunnerForegroundService.ACTION_PAUSE, popStartedService(activity)?.action)

        TestRunnerRepository.setPaused(true, "Paused")
        flushMainLooper()
        assertEquals("Resume", btnPauseResume.text.toString())
        assertTrue(tvEta.text.toString().contains("Paused"))

        btnPauseResume.performClick()
        flushMainLooper()
        assertEquals(TestRunnerForegroundService.ACTION_RESUME, popStartedService(activity)?.action)

        TestRunnerRepository.setConnectedWireGuardServer("Surfshark: Germany — Frankfurt")
        flushMainLooper()
        assertEquals(View.VISIBLE, btnDisconnect.visibility)
        btnDisconnect.performClick()
        flushMainLooper()
        assertEquals(TestRunnerForegroundService.ACTION_DISCONNECT_WG, popStartedService(activity)?.action)
    }

    @Test
    fun tvHeaderDialogsOpenCleanlyAndSaveTvConfig() {
        seedCatalog(sampleServers(3))
        val activity = launchTvActivity()

        activity.findViewById<View>(R.id.btnAdvancedSettings).performClick()
        flushMainLooper()
        val settingsDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue(settingsDialog.isShowing)
        val tvSection = settingsDialog.findViewById<LinearLayout>(R.id.llSettingsTvConfig)!!
        assertEquals("TV config section must be VISIBLE on Google TV", View.VISIBLE, tvSection.visibility)
        settingsDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        flushMainLooper()
        assertFalse(settingsDialog.isShowing)

        activity.findViewById<View>(R.id.btnKeyHelp).performClick()
        flushMainLooper()
        val guideDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue(guideDialog.isShowing)
        assertEquals("Close", guideDialog.getButton(AlertDialog.BUTTON_NEUTRAL).text.toString())
        assertEquals("All Vendors", guideDialog.getButton(AlertDialog.BUTTON_NEGATIVE).text.toString())
        assertEquals("Open Portal", guideDialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
        guideDialog.dismiss()

        activity.findViewById<View>(R.id.btnTipJar).performClick()
        flushMainLooper()
        val tipDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue(tipDialog.isShowing)
        assertEquals("Close", tipDialog.getButton(AlertDialog.BUTTON_NEUTRAL).text.toString())
        assertEquals("Copy Link", tipDialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
        tipDialog.dismiss()

        activity.findViewById<View>(R.id.btnLogsMenu).performClick()
        flushMainLooper()
        val logsDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue(logsDialog.isShowing)
        logsDialog.dismiss()

        activity.findViewById<View>(R.id.btnTvFilterMore).performClick()
        flushMainLooper()
        val pickerDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue(pickerDialog.isShowing)
        pickerDialog.dismiss()
    }

    @Test
    fun tvFilteringReflectsOnMapAndZoomsEvenAfterPreviousRun() {
        val servers = sampleServers(6) // 3 Europe (Frankfurt, Amsterdam, Berlin), 1 US, 1 JP, 1 IL
        seedCatalog(servers)
        TestRunnerRepository.resetForServerRun(servers)
        TestRunnerRepository.updateResult(
            LocationTestResult(
                servers[0].displayName(), servers[0], TestStatus.PASS,
                check = passingCheck(ttfbMs = 130L, speedKbps = 9_500)
            )
        )
        TestRunnerRepository.markFinished("Finished")

        val activity = launchTvActivity()
        layoutAtTvViewport(activity)
        flushMainLooper()

        val worldMap = activity.findViewById<WorldMapView>(R.id.worldMapView)
        val legendWorking = activity.findViewById<TextView>(R.id.tvMapLegendWorking)
        val legendQueued = activity.findViewById<TextView>(R.id.tvMapLegendQueued)
        val initialZoom = worldMap.currentViewport.zoomFactor
        assertTrue("Global view should be wide (zoom=${initialZoom}x)", initialZoom < 1.35)

        // Click Europe filter after a completed global run -> map must drop US/JP/IL and zoom into Europe!
        activity.findViewById<MaterialButton>(R.id.btnTvFilterEurope).performClick()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))

        assertTrue("Working count should preserve Frankfurt (1), got: ${legendWorking.text}", legendWorking.text.toString().contains("1"))
        assertTrue("Queued count should reflect only remaining 2 Europe servers, got: ${legendQueued.text}", legendQueued.text.toString().contains("2"))
        val europeZoom = worldMap.currentViewport.zoomFactor
        assertTrue(
            "Map should auto-zoom into Europe (zoom=${europeZoom}x, initial=${initialZoom}x)",
            europeZoom >= 2.0 && europeZoom > initialZoom + 1.0
        )

        // Click All -> map zooms back out to initial global framing
        activity.findViewById<MaterialButton>(R.id.btnTvFilterAll).performClick()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
        assertEquals(initialZoom, worldMap.currentViewport.zoomFactor, 0.05)
    }

    @Test
    fun tvStartButtonIndicatesStartingImmediatelyWhileLoadingLocations() {
        seedCatalog(sampleServers(4))
        val activity = launchTvActivity()

        val btnStartStop = activity.findViewById<MaterialButton>(R.id.btnTvStartStop)
        val progress = activity.findViewById<View>(R.id.progressTvRunner)
        val btnTestCurrent = activity.findViewById<View>(R.id.btnTvTestCurrent)

        assertTrue(btnStartStop.text.toString().startsWith("Start Test"))
        btnStartStop.performClick()
        flushMainLooper()

        assertTrue(
            "Start button must immediately indicate Starting/Stop after click (got: ${btnStartStop.text})",
            btnStartStop.text.toString().contains("Starting")
        )
        assertEquals(View.VISIBLE, progress.visibility)
        assertEquals(View.GONE, btnTestCurrent.visibility)
        assertEquals(
            TestRunnerForegroundService.ACTION_START_WIREGUARD_BATCH,
            popStartedService(activity)?.action
        )
    }
}
