package com.streamchecker.vpn.ui

import android.app.Application
import android.content.pm.PackageManager
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.materialswitch.MaterialSwitch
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
@Config(sdk = [34], qualifiers = "w360dp-h640dp-port-xhdpi")
class PhoneMainActivityUiTest {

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
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, false)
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

    private fun popStartedService(activity: MainActivity) =
        shadowOf(activity).nextStartedService ?: shadowOf(app).nextStartedService

    private fun passingCheck(ttfbMs: Long, speedKbps: Int) = StreamCheckResult(
        playlistOk = true,
        playlistHttpCode = 200,
        playlistLatencyMs = 80L,
        channelsFound = 50,
        playlistError = null,
        streamOk = true,
        testedChannelName = "HD News",
        streamHttpCode = 200,
        streamContentType = "video/mp2t",
        streamTtfbMs = ttfbMs,
        streamBytesRead = 131072,
        streamSpeedKbps = speedKbps,
        streamFormatDetected = "MPEG-TS",
        streamError = null,
        usedUserAgent = "TiviMate/4.7.0"
    )

    private fun sampleServers(): List<VpnServer> = listOf(
        VpnServer(VpnVendor.SURFSHARK, "de-fra.prod.surfshark.com", "Germany", "DE", "Frankfurt", "Europe", "de-fra.prod.surfshark.com", 51820, dummyPubKey, 20, latitude = 50.11, longitude = 8.68),
        VpnServer(VpnVendor.SURFSHARK, "nl-ams.prod.surfshark.com", "Netherlands", "NL", "Amsterdam", "Europe", "nl-ams.prod.surfshark.com", 51820, dummyPubKey, 10, latitude = 52.37, longitude = 4.89),
        VpnServer(VpnVendor.SURFSHARK, "us-nyc.prod.surfshark.com", "United States", "US", "New York", "Americas", "us-nyc.prod.surfshark.com", 51820, dummyPubKey, 65, latitude = 40.71, longitude = -74.0)
    )

    private fun launchPhoneActivity(): MainActivity {
        val servers = sampleServers()
        val json = VpnServerCatalog().serializeCompactServers(servers)
        prefs.setCachedCatalogJson(VpnVendor.SURFSHARK, json, System.currentTimeMillis())
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        flushMainLooper()
        return activity
    }

    private fun flushMainLooper() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun phoneModeShowsScrollableBodyAndHidesTvDashboard() {
        val activity = launchPhoneActivity()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.rootScroll).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.llPhoneBody).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.tvDashboard).visibility)
    }

    @Test
    fun phoneSetupFieldsAutoCollapseWhileRunningAndExpandOnTap() {
        val activity = launchPhoneActivity()
        val setupFields = activity.findViewById<View>(R.id.llPhoneSetupFields)
        val collapsedCard = activity.findViewById<View>(R.id.cardPhoneSetupCollapsed)
        val btnPauseResume = activity.findViewById<MaterialButton>(R.id.btnPauseResume)
        val btnTestCurrent = activity.findViewById<MaterialButton>(R.id.btnTestCurrent)
        val tvEta = activity.findViewById<TextView>(R.id.tvRunnerEta)

        assertEquals(View.VISIBLE, setupFields.visibility)
        assertEquals(View.GONE, collapsedCard.visibility)

        TestRunnerRepository.resetForServerRun(sampleServers())
        TestRunnerRepository.updateEta(90_000L)
        flushMainLooper()

        assertEquals("VPN & Stream setup fields must collapse while testing", View.GONE, setupFields.visibility)
        assertEquals(View.VISIBLE, collapsedCard.visibility)
        assertEquals(View.VISIBLE, btnPauseResume.visibility)
        assertEquals(View.GONE, btnTestCurrent.visibility)
        assertEquals(View.VISIBLE, tvEta.visibility)
        assertTrue(tvEta.text.toString().contains("1m 30s"))

        collapsedCard.performClick()
        flushMainLooper()
        assertEquals(View.VISIBLE, setupFields.visibility)

        collapsedCard.performClick()
        flushMainLooper()
        assertEquals(View.GONE, setupFields.visibility)
    }

    @Test
    fun phoneQuickFiltersAndCollapsibleWorldMapWork() {
        val activity = launchPhoneActivity()
        val mapHeader = activity.findViewById<View>(R.id.llPhoneMapHeader)
        val mapContent = activity.findViewById<View>(R.id.llPhoneMapContent)
        val summary = activity.findViewById<TextView>(R.id.tvLocationsSummary)

        assertEquals(View.VISIBLE, mapContent.visibility)
        mapHeader.performClick()
        flushMainLooper()
        assertEquals(View.GONE, mapContent.visibility)
        mapHeader.performClick()
        flushMainLooper()
        assertEquals(View.VISIBLE, mapContent.visibility)

        activity.findViewById<MaterialButton>(R.id.btnPhoneFilterEurope).performClick()
        flushMainLooper()
        assertTrue("Expected 2 / 3 selected, got: ${summary.text}", summary.text.toString().contains("2 / 3"))

        activity.findViewById<MaterialButton>(R.id.btnPhoneFilterLastWorked).performClick()
        flushMainLooper()
        assertTrue("Expected 1 / 3 selected, got: ${summary.text}", summary.text.toString().contains("1 / 3"))

        activity.findViewById<MaterialButton>(R.id.btnPhoneFilterAll).performClick()
        flushMainLooper()
        assertTrue("Expected All 3, got: ${summary.text}", summary.text.toString().contains("All 3"))
    }

    @Test
    fun phoneComparisonSortChipsAndLocationDetailsConnectWork() {
        val servers = sampleServers()
        val activity = launchPhoneActivity()

        TestRunnerRepository.resetForServerRun(servers, stopOnFirstWorking = false)
        TestRunnerRepository.updateResult(
            LocationTestResult(
                servers[0].displayName(), servers[0], TestStatus.PASS,
                exitIp = ExitIpInfo("198.51.100.10", "Germany", "Frankfurt"),
                check = passingCheck(ttfbMs = 95L, speedKbps = 8_000)
            )
        )
        TestRunnerRepository.updateResult(
            LocationTestResult(
                servers[2].displayName(), servers[2], TestStatus.PASS,
                exitIp = ExitIpInfo("198.51.100.20", "United States", "New York"),
                check = passingCheck(ttfbMs = 310L, speedKbps = 22_000)
            )
        )
        TestRunnerRepository.markFinished("Finished")
        flushMainLooper()

        val cardComparison = activity.findViewById<View>(R.id.cardWorkingComparison)
        assertEquals(View.VISIBLE, cardComparison.visibility)

        activity.findViewById<Chip>(R.id.chipCompareSpeed).isChecked = true
        flushMainLooper()
        activity.findViewById<Chip>(R.id.chipCompareLoad).isChecked = true
        flushMainLooper()
        activity.findViewById<Chip>(R.id.chipCompareLatency).isChecked = true
        flushMainLooper()

        val rowsContainer = activity.findViewById<LinearLayout>(R.id.llComparisonRows)
        assertTrue("Comparison rows should be populated", rowsContainer.childCount >= 2)
        rowsContainer.getChildAt(0).performClick()
        flushMainLooper()

        val dialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        val btnConnect = dialog.findViewById<MaterialButton>(R.id.btnLocDialogConnect)!!
        assertEquals("Connect VPN", btnConnect.text.toString())
        btnConnect.performClick()
        flushMainLooper()

        val startedIntent = popStartedService(activity)
        assertNotNull(startedIntent)
        assertEquals(TestRunnerForegroundService.ACTION_CONNECT_SINGLE_WG, startedIntent!!.action)
        assertEquals(servers[0].id, startedIntent.getStringExtra(TestRunnerForegroundService.EXTRA_SINGLE_SERVER_ID))
    }

    @Test
    fun phoneAdvancedSettingsHidesTvFieldsAndSavesPreferences() {
        val activity = launchPhoneActivity()
        activity.findViewById<View>(R.id.btnAdvancedSettings).performClick()
        flushMainLooper()

        val dialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        val tvSection = dialog.findViewById<View>(R.id.llSettingsTvConfig)!!
        assertEquals("TV-only config section must be GONE on Phone", View.GONE, tvSection.visibility)

        val swSmart = dialog.findViewById<MaterialSwitch>(R.id.switchSettingsSmartOrder)!!
        val swStop = dialog.findViewById<MaterialSwitch>(R.id.switchSettingsStopOnFirst)!!
        swSmart.isChecked = false
        swStop.isChecked = true

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        flushMainLooper()

        assertFalse("Smart Test Order should persist as false", prefs.smartTestOrder)
        assertTrue("Stop on First Working should persist as true", prefs.stopOnFirstWorking)
    }

    @Test
    fun phoneFilteringZoomsMapAndStartIndicatesStartingImmediately() {
        val activity = launchPhoneActivity()
        val phoneMap = activity.findViewById<WorldMapView>(R.id.phoneWorldMapView)
        phoneMap.measure(
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY)
        )
        phoneMap.layout(0, 0, 640, 360)

        // Filter to Europe -> Phone map should zoom into Europe and reflect 2 locations
        activity.findViewById<MaterialButton>(R.id.btnPhoneFilterEurope).performClick()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
        assertTrue(
            "Phone map title should show Europe filter (got: ${activity.findViewById<TextView>(R.id.tvPhoneMapTitle).text})",
            activity.findViewById<TextView>(R.id.tvPhoneMapTitle).text.toString().contains("Europe")
        )
        assertTrue(
            "Phone map should zoom into Europe (zoom=${phoneMap.currentViewport.zoomFactor}x)",
            phoneMap.currentViewport.zoomFactor >= 2.0
        )

        // Click Start button -> immediately indicates Starting and collapses setup fields
        val btnStartStop = activity.findViewById<MaterialButton>(R.id.btnStartStop)
        btnStartStop.performClick()
        flushMainLooper()

        assertTrue(
            "Phone Start button must immediately indicate Starting (got: ${btnStartStop.text})",
            btnStartStop.text.toString().contains("Starting")
        )
        assertEquals(View.GONE, activity.findViewById<View>(R.id.llPhoneSetupFields).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.progressRunner).visibility)
        assertEquals(
            TestRunnerForegroundService.ACTION_START_WIREGUARD_BATCH,
            popStartedService(activity)?.action
        )
    }
}
