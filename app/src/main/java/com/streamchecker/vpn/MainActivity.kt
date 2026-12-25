package com.streamchecker.vpn

import android.Manifest
import android.app.Activity
import android.app.UiModeManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.streamchecker.vpn.billing.TipCatalog
import com.streamchecker.vpn.databinding.ActivityMainBinding
import com.streamchecker.vpn.model.LocationTestResult
import com.streamchecker.vpn.model.ParsedWireGuardConf
import com.streamchecker.vpn.model.RunnerSnapshot
import com.streamchecker.vpn.model.TestConfig
import com.streamchecker.vpn.model.TestStatus
import com.streamchecker.vpn.model.VpnServer
import com.streamchecker.vpn.model.VpnVendor
import com.streamchecker.vpn.runner.RunEtaTracker
import com.streamchecker.vpn.runner.TestRunnerForegroundService
import com.streamchecker.vpn.runner.TestRunnerRepository
import com.streamchecker.vpn.storage.PrefsStore
import com.streamchecker.vpn.sync.DiscoveredSyncPeer
import com.streamchecker.vpn.sync.LanSyncManager
import com.streamchecker.vpn.sync.LanSyncReceiverSession
import com.streamchecker.vpn.ui.ComparisonSortMode
import com.streamchecker.vpn.ui.GeoLocationLookup
import com.streamchecker.vpn.ui.LocationPickerAdapter
import com.streamchecker.vpn.ui.LocationPickerFilterState
import com.streamchecker.vpn.ui.LocationRegionFilter
import com.streamchecker.vpn.ui.MapPinStatus
import com.streamchecker.vpn.ui.PhoneSetupCollapseController
import com.streamchecker.vpn.ui.QualityBadgeStyler
import com.streamchecker.vpn.ui.ResultsAdapter
import com.streamchecker.vpn.ui.TvCombinedCardLayoutPlanner
import com.streamchecker.vpn.ui.TvFocusStyler
import com.streamchecker.vpn.ui.TvLocationCardEntry
import com.streamchecker.vpn.ui.TvLocationsCardAdapter
import com.streamchecker.vpn.ui.WorkingComparisonHelper
import com.streamchecker.vpn.vpn.VendorSetupGuides
import com.streamchecker.vpn.vpn.VpnServerCatalog
import com.streamchecker.vpn.vpn.WireGuardConfParser
import com.streamchecker.vpn.vpn.WireGuardVpnManager
import kotlinx.coroutines.launch
import java.io.Closeable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: PrefsStore
    private lateinit var adapter: ResultsAdapter
    private val catalog = VpnServerCatalog()
    private val phoneSetupCollapse = PhoneSetupCollapseController()

    private var isTvMode: Boolean = false
    private var tvLocationsAdapter: TvLocationsCardAdapter? = null
    private var tvLocationsLayoutManager: GridLayoutManager? = null
    private var isPhoneMapExpanded: Boolean = true
    private var currentVendor: VpnVendor = VpnVendor.SURFSHARK
    private var availableServers: List<VpnServer> = emptyList()
    private var activeQuickFilter: LocationRegionFilter? = LocationRegionFilter.ALL
    private var showWorkingOnly: Boolean = false
    private var comparisonSortMode: ComparisonSortMode = ComparisonSortMode.BEST_OVERALL
    private var showAllComparisonRows: Boolean = false
    private var suppressKeyTextWatcher: Boolean = false
    private var pendingVpnAction: (() -> Unit)? = null

    private val requestNotifPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* optional */ }

    private val requestVpnPermission = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            pendingVpnAction?.invoke()
        } else {
            toast("Android VPN permission is required for WireGuard switching.")
        }
        pendingVpnAction = null
    }

    private val pickWireGuardFiles = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            importWireGuardFiles(uris)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootOuter) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        prefs = PrefsStore(this)
        currentVendor = prefs.selectedVendor
        setupUi()
        restorePrefs()
        selectVendor(currentVendor, savePrevious = false, forceRefreshApi = autoRefreshCatalogOnStart)
        observeRunnerState()
        requestNotificationPermissionIfNeeded()
    }

    override fun onPause() {
        savePrefsFromInputs()
        super.onPause()
    }

    private fun connectToVpnServer(server: VpnServer) {
        val vendor = server.vendor
        val key = server.privateKeyOverride ?: prefs.getPrivateKey(vendor)
        val addr = server.addressOverride ?: prefs.getInterfaceAddress(vendor)
        val dns = server.dnsOverride ?: prefs.getInterfaceDns(vendor)
        if (key.isBlank()) {
            toast("Missing WireGuard private key for ${vendor.displayName}.")
            return
        }
        val displayLabel = GeoLocationLookup.formatFlagAndCity(server, server.displayName())
        ensureVpnPermissionThen {
            toast("Connecting VPN to $displayLabel...")
            ContextCompat.startForegroundService(
                this,
                TestRunnerForegroundService.connectSingleWireGuardIntent(
                    context = this,
                    vendor = vendor,
                    privateKey = key,
                    interfaceAddress = addr,
                    interfaceDns = dns,
                    server = server
                )
            )
        }
    }

    private fun setupUi() {
        adapter = ResultsAdapter(
            onReconnectClick = { server -> connectToVpnServer(server) },
            onTraceClick = { item ->
                val trace = item.check?.diagnosticTrace ?: "No trace recorded."
                themedDialog("HTTP Trace — ${item.server?.displayName() ?: item.location}", R.drawable.ic_logs)
                    .setMessage(trace)
                    .setNeutralButton("Close", null)
                    .setPositiveButton("Copy") { _, _ -> copyToClipboard("HTTP Trace", trace) }
                    .show()
            },
            onItemClick = { item -> showLocationDetailsDialog(item) }
        )

        binding.rvResults.layoutManager = LinearLayoutManager(this)
        binding.rvResults.adapter = adapter

        // Top bar & footer actions
        binding.btnSyncDevices.setOnClickListener { openLanSyncDialog() }
        binding.btnTipJar.setOnClickListener { openTipJarDialog() }
        binding.btnFooterTipJar.setOnClickListener { openTipJarDialog() }
        binding.btnKeyHelp.setOnClickListener { showVendorSetupGuideDialog(currentVendor) }
        binding.btnLogsMenu.setOnClickListener { showLogsOrReportMenu() }
        binding.btnAdvancedSettings.setOnClickListener { openAdvancedSettingsDialog() }
        binding.tvAdvancedSummary.setOnClickListener { openAdvancedSettingsDialog() }

        // Auto-detect vendor if user pastes a full .conf block directly into the key input
        binding.etWgPrivateKey.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (suppressKeyTextWatcher) return
                val text = s?.toString().orEmpty()
                if (WireGuardConfParser.looksLikeConf(text)) {
                    val parsed = WireGuardConfParser.parseConf(text, "Pasted Config")
                    if (parsed != null) {
                        applyImportedConfigs(listOf(parsed), sourceNote = "pasted config")
                        return
                    }
                }
                updateVendorStatusLabel()
            }
        })

        binding.btnImportConf.setOnClickListener {
            launchWireGuardFilePicker()
        }

        binding.btnDisconnectWg.setOnClickListener {
            ContextCompat.startForegroundService(
                this,
                TestRunnerForegroundService.disconnectWireGuardIntent(this)
            )
        }

        binding.rowLocationsPicker.setOnClickListener {
            openVendorAndLocationsDialog()
        }

        // Phone one-tap Quick Location Filter bar (adapted from TV UI)
        binding.btnPhoneFilterAll.setOnClickListener { applyQuickLocationFilter(LocationRegionFilter.ALL) }
        binding.btnPhoneFilterLastWorked.setOnClickListener { applyQuickLocationFilter(LocationRegionFilter.LAST_WORKED) }
        binding.btnPhoneFilterOnePerCountry.setOnClickListener { applyQuickLocationFilter(LocationRegionFilter.ONE_PER_COUNTRY) }
        binding.btnPhoneFilterEurope.setOnClickListener { applyQuickLocationFilter(LocationRegionFilter.EUROPE) }
        binding.btnPhoneFilterAmericas.setOnClickListener { applyQuickLocationFilter(LocationRegionFilter.AMERICAS) }
        binding.btnPhoneFilterAsia.setOnClickListener { applyQuickLocationFilter(LocationRegionFilter.ASIA_PACIFIC) }
        binding.btnPhoneFilterMeAfrica.setOnClickListener { applyQuickLocationFilter(LocationRegionFilter.ME_AFRICA) }

        // Phone collapsible Global Test Map (adapted from TV UI)
        binding.llPhoneMapHeader.setOnClickListener {
            isPhoneMapExpanded = !isPhoneMapExpanded
            binding.llPhoneMapContent.visibility = if (isPhoneMapExpanded) View.VISIBLE else View.GONE
            binding.tvPhoneMapToggle.text = if (isPhoneMapExpanded) "Hide \u25B4" else "Show \u25BE"
            renderPhoneWorldMap(TestRunnerRepository.snapshot.value)
        }

        binding.btnPasteUrl.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
            if (!text.isNullOrEmpty()) {
                binding.etM3uUrl.setText(text)
                prefs.m3uUrl = text
                toast("Pasted URL from clipboard")
            } else {
                toast("Clipboard is empty")
            }
        }

        binding.chipGroupCompareSort.setOnCheckedStateChangeListener { _, checkedIds ->
            comparisonSortMode = when (checkedIds.firstOrNull()) {
                R.id.chipCompareLatency -> ComparisonSortMode.LOWEST_LATENCY
                R.id.chipCompareSpeed -> ComparisonSortMode.HIGHEST_SPEED
                R.id.chipCompareLoad -> ComparisonSortMode.LOWEST_LOAD
                else -> ComparisonSortMode.BEST_OVERALL
            }
            renderResults(TestRunnerRepository.snapshot.value)
        }

        binding.btnComparisonToggleAll.setOnClickListener {
            showAllComparisonRows = !showAllComparisonRows
            renderResults(TestRunnerRepository.snapshot.value)
        }

        binding.chipFilterWorking.setOnCheckedChangeListener { _, isChecked ->
            showWorkingOnly = isChecked
            renderResults(TestRunnerRepository.snapshot.value)
        }

        binding.btnStartStop.setOnClickListener {
            if (TestRunnerRepository.snapshot.value.isRunning) {
                startService(TestRunnerForegroundService.stopIntent(this))
            } else {
                showAllComparisonRows = false
                startWireGuardAutoTest()
            }
        }

        binding.btnPauseResume.setOnClickListener {
            togglePauseResume()
        }

        binding.btnTestCurrent.setOnClickListener {
            val config = buildConfigOrWarn(requireVpnCredentials = false) ?: return@setOnClickListener
            TestRunnerRepository.markStarting("Testing current connection...")
            ContextCompat.startForegroundService(
                this,
                TestRunnerForegroundService.testCurrentOnlyIntent(this, config)
            )
        }

        binding.cardPhoneSetupCollapsed.setOnClickListener {
            val running = TestRunnerRepository.snapshot.value.isRunning
            applyPhoneSetupCollapse(isRunning = running, toggledByUser = true)
        }

        activeQuickFilter = if (prefs.isSelectAllLocations(currentVendor)) LocationRegionFilter.ALL else null
        isTvMode = isTelevisionDevice()
        if (isTvMode) {
            setupTvDashboard()
        } else {
            binding.rootScroll.visibility = View.VISIBLE
            binding.llPhoneBody.visibility = View.VISIBLE
            binding.tvDashboard.tvDashboardRoot.visibility = View.GONE
            updateQuickFilterButtons()
        }
    }

    private fun setupTvDashboard() {
        binding.rootScroll.visibility = View.GONE
        binding.llPhoneBody.visibility = View.GONE
        val tv = binding.tvDashboard
        tv.tvDashboardRoot.visibility = View.VISIBLE

        // TV-only: slightly larger logo, bolder title, clear focusable header icons, and native single-viewport framing (no NestedScrollView ancestor)
        val dp = resources.displayMetrics.density
        val logoSizePx = (48f * dp).toInt()
        binding.ivAppLogo.layoutParams = binding.ivAppLogo.layoutParams.apply {
            width = logoSizePx
            height = logoSizePx
        }
        binding.tvAppTitle.textSize = 19f
        binding.llHeaderBar.setPadding(
            (14f * dp).toInt(),
            (10f * dp).toInt(),
            (14f * dp).toInt(),
            (2f * dp).toInt()
        )

        val headerIconSizePx = (40f * dp).toInt()
        val headerIconPadPx = (6f * dp).toInt()
        val headerIconGapPx = (4f * dp).toInt()
        listOf(
            binding.btnSyncDevices,
            binding.btnTipJar,
            binding.btnKeyHelp,
            binding.btnLogsMenu,
            binding.btnAdvancedSettings
        ).forEach { btn ->
            btn.layoutParams = (btn.layoutParams as LinearLayout.LayoutParams).apply {
                width = headerIconSizePx
                height = headerIconSizePx
                marginStart = headerIconGapPx
            }
            btn.setPadding(headerIconPadPx, headerIconPadPx, headerIconPadPx, headerIconPadPx)
            btn.scaleType = ImageView.ScaleType.FIT_CENTER
            TvFocusStyler.styleHeaderIcon(btn)
        }

        // Crisp 10-foot D-pad focus highlights for top controls
        val teal = ContextCompat.getColor(this, R.color.surfshark_teal)
        val darkBg = ContextCompat.getColor(this, R.color.surface_dark)
        val onPrimary = Color.parseColor("#041F20")
        val primaryText = ContextCompat.getColor(this, R.color.text_primary)
        val divider = ContextCompat.getColor(this, R.color.divider)
        val failColor = ContextCompat.getColor(this, R.color.status_fail)

        TvFocusStyler.styleSummaryRow(tv.llTvConfigSummaryRow)
        TvFocusStyler.styleActionButton(
            button = tv.btnTvGetConfigFromPhone,
            isPrimaryFilled = false,
            restingStrokeColor = teal,
            restingFillColor = darkBg,
            restingTextColor = teal
        )
        TvFocusStyler.styleActionButton(
            button = tv.btnTvStartStop,
            isPrimaryFilled = true,
            restingStrokeColor = teal,
            restingFillColor = teal,
            restingTextColor = onPrimary
        )
        TvFocusStyler.styleActionButton(
            button = tv.btnTvTestCurrent,
            isPrimaryFilled = false,
            restingStrokeColor = divider,
            restingFillColor = darkBg,
            restingTextColor = primaryText
        )
        TvFocusStyler.styleActionButton(
            button = tv.btnTvDisconnect,
            isPrimaryFilled = false,
            restingStrokeColor = failColor,
            restingFillColor = darkBg,
            restingTextColor = failColor
        )
        TvFocusStyler.styleActionButton(
            button = tv.btnTvFilterMore,
            isPrimaryFilled = false,
            restingStrokeColor = divider,
            restingFillColor = Color.TRANSPARENT,
            restingTextColor = teal
        )

        // Bounded D-pad navigable 2-column Locations & Metrics RecyclerView (2 locations per row; divider spans 2)
        val locationsAdapter = TvLocationsCardAdapter(
            onItemClick = { item -> showLocationDetailsDialog(item) },
            onItemFocusChanged = { pinId, hasFocus ->
                tv.worldMapView.setHighlightedPinId(if (hasFocus) pinId else null)
            }
        )
        val gridLm = GridLayoutManager(this, 2).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    return if (locationsAdapter.getItemViewType(position) == TvLocationsCardAdapter.VIEW_TYPE_DIVIDER) {
                        2
                    } else {
                        1
                    }
                }
            }
        }
        tvLocationsAdapter = locationsAdapter
        tvLocationsLayoutManager = gridLm
        tv.rvTvCombinedLocations.setHasFixedSize(true)
        tv.rvTvCombinedLocations.layoutManager = gridLm
        tv.rvTvCombinedLocations.adapter = locationsAdapter
        (tv.rvTvCombinedLocations.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        tv.rvTvCombinedLocations.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                updateTvCombinedFooter()
            }
        })

        tv.llTvConfigSummaryRow.setOnClickListener { openAdvancedSettingsDialog() }
        tv.btnTvGetConfigFromPhone.setOnClickListener { openLanSyncDialog() }

        tv.btnTvStartStop.setOnClickListener {
            if (TestRunnerRepository.snapshot.value.isRunning) {
                startService(TestRunnerForegroundService.stopIntent(this))
            } else {
                showAllComparisonRows = false
                startWireGuardAutoTest()
            }
        }

        tv.btnTvPauseResume.setOnClickListener {
            togglePauseResume()
        }

        tv.btnTvTestCurrent.setOnClickListener {
            val config = buildConfigOrWarn(requireVpnCredentials = false) ?: return@setOnClickListener
            TestRunnerRepository.markStarting("Testing current connection...")
            ContextCompat.startForegroundService(
                this,
                TestRunnerForegroundService.testCurrentOnlyIntent(this, config)
            )
        }

        tv.btnTvDisconnect.setOnClickListener {
            ContextCompat.startForegroundService(
                this,
                TestRunnerForegroundService.disconnectWireGuardIntent(this)
            )
        }

        tv.btnTvFilterAll.setOnClickListener { applyQuickLocationFilter(LocationRegionFilter.ALL) }
        tv.btnTvFilterLastWorked.setOnClickListener { applyQuickLocationFilter(LocationRegionFilter.LAST_WORKED) }
        tv.btnTvFilterOnePerCountry.setOnClickListener { applyQuickLocationFilter(LocationRegionFilter.ONE_PER_COUNTRY) }
        tv.btnTvFilterEurope.setOnClickListener { applyQuickLocationFilter(LocationRegionFilter.EUROPE) }
        tv.btnTvFilterAmericas.setOnClickListener { applyQuickLocationFilter(LocationRegionFilter.AMERICAS) }
        tv.btnTvFilterAsia.setOnClickListener { applyQuickLocationFilter(LocationRegionFilter.ASIA_PACIFIC) }
        tv.btnTvFilterMeAfrica.setOnClickListener { applyQuickLocationFilter(LocationRegionFilter.ME_AFRICA) }
        tv.btnTvFilterMore.setOnClickListener { openVendorAndLocationsDialog() }

        tv.btnTvSortBest.setOnClickListener {
            comparisonSortMode = ComparisonSortMode.BEST_OVERALL
            updateTvSortButtons()
            renderResults(TestRunnerRepository.snapshot.value)
            tv.rvTvCombinedLocations.scrollToPosition(0)
        }
        tv.btnTvSortLatency.setOnClickListener {
            comparisonSortMode = ComparisonSortMode.LOWEST_LATENCY
            updateTvSortButtons()
            renderResults(TestRunnerRepository.snapshot.value)
            tv.rvTvCombinedLocations.scrollToPosition(0)
        }
        tv.btnTvSortSpeed.setOnClickListener {
            comparisonSortMode = ComparisonSortMode.HIGHEST_SPEED
            updateTvSortButtons()
            renderResults(TestRunnerRepository.snapshot.value)
            tv.rvTvCombinedLocations.scrollToPosition(0)
        }
        tv.btnTvSortLoad.setOnClickListener {
            comparisonSortMode = ComparisonSortMode.LOWEST_LOAD
            updateTvSortButtons()
            renderResults(TestRunnerRepository.snapshot.value)
            tv.rvTvCombinedLocations.scrollToPosition(0)
        }

        updateTvSortButtons()
        updateQuickFilterButtons()

        // Smart initial D-pad focus: highlight Get Config from Phone until configured, then Start Test
        val hasUrl = prefs.m3uUrl.isNotBlank()
        val hasCreds = currentVendor == VpnVendor.CUSTOM ||
            WireGuardConfParser.isRawPrivateKey(prefs.getPrivateKey(currentVendor))
        tv.tvDashboardRoot.post {
            if (!hasUrl || !hasCreds) {
                tv.btnTvGetConfigFromPhone.requestFocus()
            } else {
                tv.btnTvStartStop.requestFocus()
            }
        }
    }

    private fun togglePauseResume() {
        val snap = TestRunnerRepository.snapshot.value
        if (!snap.isRunning) return
        val intent = if (snap.isPaused) {
            TestRunnerForegroundService.resumeIntent(this)
        } else {
            TestRunnerForegroundService.pauseIntent(this)
        }
        startService(intent)
    }

    private fun applyQuickLocationFilter(filter: LocationRegionFilter) {
        if (availableServers.isEmpty()) {
            toast("Loading ${currentVendor.displayName} locations...")
            return
        }
        val state = LocationPickerFilterState(
            allServers = availableServers,
            selectedIds = mutableSetOf(),
            lastWorkedIds = prefs.getLastWorkedServerIds(currentVendor)
        )
        val matches = state.setRegion(filter, replaceSelectionWithMatches = true)
        if (matches.isEmpty()) {
            val msg = if (filter == LocationRegionFilter.LAST_WORKED) {
                "No working locations saved yet — run a test first."
            } else {
                "No ${currentVendor.displayName} servers in this filter."
            }
            toast(msg)
            return
        }
        if (filter == LocationRegionFilter.ALL) {
            prefs.setSelectAllLocations(currentVendor, true)
            prefs.setSelectedServerIds(currentVendor, emptySet())
        } else {
            prefs.setSelectAllLocations(currentVendor, false)
            prefs.setSelectedServerIds(currentVendor, matches.map { it.id }.toSet())
        }
        activeQuickFilter = filter
        updateLocationsSummaryUi()
        val snap = TestRunnerRepository.snapshot.value
        if (isTvMode) {
            renderTvDashboard(snap)
        } else {
            renderPhoneWorldMap(snap)
        }
    }

    private fun styleQuickToggleButton(button: MaterialButton, active: Boolean) {
        if (isTvMode) {
            TvFocusStyler.styleToggleButton(button, active)
            return
        }
        val teal = ContextCompat.getColor(this, R.color.surfshark_teal)
        val darkBg = ContextCompat.getColor(this, R.color.surface_dark)
        val bgText = ContextCompat.getColor(this, R.color.bg_dark)
        val primaryText = ContextCompat.getColor(this, R.color.text_primary)
        val divider = ContextCompat.getColor(this, R.color.divider)

        if (active) {
            button.backgroundTintList = ColorStateList.valueOf(teal)
            button.setTextColor(bgText)
            button.strokeColor = ColorStateList.valueOf(teal)
        } else {
            button.backgroundTintList = ColorStateList.valueOf(darkBg)
            button.setTextColor(primaryText)
            button.strokeColor = ColorStateList.valueOf(divider)
        }
    }

    private fun updateQuickFilterButtons() {
        val total = availableServers.size
        val lastWorkedCount = LocationPickerFilterState(
            allServers = availableServers,
            selectedIds = mutableSetOf(),
            lastWorkedIds = prefs.getLastWorkedServerIds(currentVendor)
        ).lastWorkedMatchCount()

        val allLabel = if (total > 0) "All ($total)" else "All"
        val lastWorkedLabel = if (lastWorkedCount > 0) "\u2713 Last Worked ($lastWorkedCount)" else "\u2713 Last Worked"

        if (isTvMode) {
            val tv = binding.tvDashboard
            tv.btnTvFilterAll.text = allLabel
            tv.btnTvFilterLastWorked.text = lastWorkedLabel
            styleQuickToggleButton(tv.btnTvFilterAll, activeQuickFilter == LocationRegionFilter.ALL)
            styleQuickToggleButton(tv.btnTvFilterLastWorked, activeQuickFilter == LocationRegionFilter.LAST_WORKED)
            styleQuickToggleButton(tv.btnTvFilterOnePerCountry, activeQuickFilter == LocationRegionFilter.ONE_PER_COUNTRY)
            styleQuickToggleButton(tv.btnTvFilterEurope, activeQuickFilter == LocationRegionFilter.EUROPE)
            styleQuickToggleButton(tv.btnTvFilterAmericas, activeQuickFilter == LocationRegionFilter.AMERICAS)
            styleQuickToggleButton(tv.btnTvFilterAsia, activeQuickFilter == LocationRegionFilter.ASIA_PACIFIC)
            styleQuickToggleButton(tv.btnTvFilterMeAfrica, activeQuickFilter == LocationRegionFilter.ME_AFRICA)
        } else {
            binding.btnPhoneFilterAll.text = allLabel
            binding.btnPhoneFilterLastWorked.text = lastWorkedLabel
            styleQuickToggleButton(binding.btnPhoneFilterAll, activeQuickFilter == LocationRegionFilter.ALL)
            styleQuickToggleButton(binding.btnPhoneFilterLastWorked, activeQuickFilter == LocationRegionFilter.LAST_WORKED)
            styleQuickToggleButton(binding.btnPhoneFilterOnePerCountry, activeQuickFilter == LocationRegionFilter.ONE_PER_COUNTRY)
            styleQuickToggleButton(binding.btnPhoneFilterEurope, activeQuickFilter == LocationRegionFilter.EUROPE)
            styleQuickToggleButton(binding.btnPhoneFilterAmericas, activeQuickFilter == LocationRegionFilter.AMERICAS)
            styleQuickToggleButton(binding.btnPhoneFilterAsia, activeQuickFilter == LocationRegionFilter.ASIA_PACIFIC)
            styleQuickToggleButton(binding.btnPhoneFilterMeAfrica, activeQuickFilter == LocationRegionFilter.ME_AFRICA)
        }
    }

    private fun updateTvSortButtons() {
        if (!isTvMode) return
        val tv = binding.tvDashboard
        TvFocusStyler.styleToggleButton(tv.btnTvSortBest, comparisonSortMode == ComparisonSortMode.BEST_OVERALL)
        TvFocusStyler.styleToggleButton(tv.btnTvSortLatency, comparisonSortMode == ComparisonSortMode.LOWEST_LATENCY)
        TvFocusStyler.styleToggleButton(tv.btnTvSortSpeed, comparisonSortMode == ComparisonSortMode.HIGHEST_SPEED)
        TvFocusStyler.styleToggleButton(tv.btnTvSortLoad, comparisonSortMode == ComparisonSortMode.LOWEST_LOAD)
    }

    private fun applyPhoneSetupCollapse(isRunning: Boolean, toggledByUser: Boolean = false) {
        if (isTvMode) return
        val state = if (toggledByUser) {
            phoneSetupCollapse.toggleWhileRunning(isRunning)
        } else {
            phoneSetupCollapse.onRunnerStateChanged(isRunning)
        }
        binding.cardPhoneSetupCollapsed.visibility = if (state.showCollapsedBar) View.VISIBLE else View.GONE
        binding.llPhoneSetupFields.visibility = if (state.showSetupFields) View.VISIBLE else View.GONE
        binding.tvPhoneSetupCollapsedToggle.text = state.toggleLabel

        if (state.showCollapsedBar) {
            val selectedCount = getSelectedServers().size
            val streamHost = try {
                Uri.parse(prefs.m3uUrl).host?.takeIf { it.isNotBlank() } ?: "Stream ready"
            } catch (_: Exception) {
                "Stream ready"
            }
            binding.tvPhoneSetupCollapsedSummary.text =
                "\uD83D\uDD12 ${currentVendor.displayName} ($selectedCount loc) • $streamHost"
            if (!state.showSetupFields && !toggledByUser) {
                currentFocus?.let { focused ->
                    focused.clearFocus()
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.hideSoftInputFromWindow(focused.windowToken, 0)
                }
            }
        }
    }

    private fun themedDialog(title: String, iconRes: Int? = null): MaterialAlertDialogBuilder {
        val header = LayoutInflater.from(this).inflate(R.layout.dialog_header_bar, null)
        val ivIcon = header.findViewById<ImageView>(R.id.ivDialogHeaderIcon)
        val tvTitle = header.findViewById<TextView>(R.id.tvDialogHeaderTitle)
        tvTitle.text = title
        if (iconRes != null) {
            ivIcon.setImageResource(iconRes)
            ivIcon.visibility = View.VISIBLE
        } else {
            ivIcon.visibility = View.GONE
        }
        return MaterialAlertDialogBuilder(this)
            .setCustomTitle(header)
    }

    private fun AlertDialog.showWithTvFocus(preferredButton: Int = AlertDialog.BUTTON_POSITIVE): AlertDialog {
        setOnShowListener {
            if (!isTvMode) return@setOnShowListener
            val teal = ContextCompat.getColor(this@MainActivity, R.color.surfshark_teal)
            val darkBg = ContextCompat.getColor(this@MainActivity, R.color.surface_dark)
            val onPrimary = Color.parseColor("#041F20")
            val primaryText = ContextCompat.getColor(this@MainActivity, R.color.text_primary)
            val divider = ContextCompat.getColor(this@MainActivity, R.color.divider)

            val pos = getButton(AlertDialog.BUTTON_POSITIVE)
            val neg = getButton(AlertDialog.BUTTON_NEGATIVE)
            val neu = getButton(AlertDialog.BUTTON_NEUTRAL)
            (pos as? MaterialButton)?.let {
                TvFocusStyler.styleActionButton(it, isPrimaryFilled = true, teal, teal, onPrimary)
            }
            listOfNotNull(neg as? MaterialButton, neu as? MaterialButton).forEach { btn ->
                val label = btn.text?.toString()?.trim().orEmpty()
                val isDismiss = label.equals("Close", ignoreCase = true) || label.equals("Cancel", ignoreCase = true)
                if (isDismiss) {
                    TvFocusStyler.styleActionButton(btn, isPrimaryFilled = false, divider, darkBg, primaryText)
                } else {
                    TvFocusStyler.styleActionButton(btn, isPrimaryFilled = false, teal, darkBg, teal)
                }
            }
            val target = getButton(preferredButton)?.takeIf { it.visibility == View.VISIBLE }
                ?: pos?.takeIf { it.visibility == View.VISIBLE }
                ?: neg?.takeIf { it.visibility == View.VISIBLE }
                ?: neu?.takeIf { it.visibility == View.VISIBLE }
            target?.post { target.requestFocus() }
        }
        show()
        return this
    }

    private fun showLogsOrReportMenu() {
        val options = arrayOf("View Full Logs", "Copy Results Report")
        themedDialog("Diagnostics & Export", R.drawable.ic_logs)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        val logs = TestRunnerRepository.logs.value
                        val body = if (logs.isEmpty()) "No logs yet." else logs.joinToString("\n")
                        themedDialog("Runner & HTTP Logs", R.drawable.ic_logs)
                            .setMessage(body)
                            .setNeutralButton("Close", null)
                            .setPositiveButton("Copy") { _, _ -> copyToClipboard("Runner Logs", body) }
                            .create()
                            .showWithTvFocus(AlertDialog.BUTTON_NEUTRAL)
                    }
                    1 -> copyResultsReport()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun openAdvancedSettingsDialog() {
        savePrefsFromInputs()
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_advanced_settings, null)
        val llTvConfig = view.findViewById<LinearLayout>(R.id.llSettingsTvConfig)
        val chipGroupTvVendor = view.findViewById<ChipGroup>(R.id.chipGroupSettingsTvVendor)
        val tilTvWgKey = view.findViewById<TextInputLayout>(R.id.tilSettingsTvWgKey)
        val etTvWgKey = view.findViewById<TextInputEditText>(R.id.etSettingsTvWgKey)
        val btnTvImportConf = view.findViewById<MaterialButton>(R.id.btnSettingsTvImportConf)
        val btnTvPasteUrl = view.findViewById<MaterialButton>(R.id.btnSettingsTvPasteUrl)
        val etTvStreamUrl = view.findViewById<TextInputEditText>(R.id.etSettingsTvStreamUrl)

        val etUa = view.findViewById<TextInputEditText>(R.id.etSettingsUserAgent)
        val etFilter = view.findViewById<TextInputEditText>(R.id.etSettingsChannelFilter)
        val tilAddr = view.findViewById<TextInputLayout>(R.id.tilSettingsWgAddress)
        val etAddr = view.findViewById<TextInputEditText>(R.id.etSettingsWgAddress)
        val chipGroupSample = view.findViewById<ChipGroup>(R.id.chipGroupSettingsSampleSize)
        val swSmartOrder = view.findViewById<MaterialSwitch>(R.id.switchSettingsSmartOrder)
        val swStop = view.findViewById<MaterialSwitch>(R.id.switchSettingsStopOnFirst)

        etUa.setText(prefs.userAgent)
        etFilter.setText(prefs.channelFilter)
        swSmartOrder.isChecked = prefs.smartTestOrder
        swStop.isChecked = prefs.stopOnFirstWorking

        val initialSampleChip = when {
            prefs.streamSampleBytes >= TestConfig.SAMPLE_2_MB -> R.id.chipSettingsSample2m
            prefs.streamSampleBytes >= TestConfig.SAMPLE_1_MB -> R.id.chipSettingsSample1m
            prefs.streamSampleBytes >= TestConfig.SAMPLE_512_KB -> R.id.chipSettingsSample512k
            else -> R.id.chipSettingsSample96k
        }
        chipGroupSample.check(initialSampleChip)

        var selectedVendorInDialog = currentVendor

        fun refreshVendorFieldsFor(vendor: VpnVendor) {
            if (vendor.requiresAccountAddress) {
                tilAddr.visibility = View.VISIBLE
                tilAddr.hint = "${vendor.displayName} WireGuard IP (e.g., 10.66.x.y/32)"
                etAddr.setText(prefs.getInterfaceAddress(vendor))
            } else {
                tilAddr.visibility = View.GONE
            }
            if (isTvMode) {
                tilTvWgKey.visibility = if (vendor == VpnVendor.CUSTOM) View.GONE else View.VISIBLE
                tilTvWgKey.hint = "${vendor.displayName} WireGuard Private Key or .conf"
                etTvWgKey.setText(prefs.getPrivateKey(vendor))
            }
        }

        if (isTvMode) {
            llTvConfig.visibility = View.VISIBLE
            etTvStreamUrl.setText(prefs.m3uUrl)

            val initialVendorChip = when (currentVendor) {
                VpnVendor.SURFSHARK -> R.id.chipSettingsTvSurfshark
                VpnVendor.NORDVPN -> R.id.chipSettingsTvNord
                VpnVendor.MULLVAD -> R.id.chipSettingsTvMullvad
                VpnVendor.IVPN -> R.id.chipSettingsTvIvpn
                VpnVendor.CUSTOM -> R.id.chipSettingsTvCustom
            }
            chipGroupTvVendor.check(initialVendorChip)
            chipGroupTvVendor.setOnCheckedStateChangeListener { _, checkedIds ->
                val picked = when (checkedIds.firstOrNull()) {
                    R.id.chipSettingsTvNord -> VpnVendor.NORDVPN
                    R.id.chipSettingsTvMullvad -> VpnVendor.MULLVAD
                    R.id.chipSettingsTvIvpn -> VpnVendor.IVPN
                    R.id.chipSettingsTvCustom -> VpnVendor.CUSTOM
                    else -> VpnVendor.SURFSHARK
                }
                if (picked != selectedVendorInDialog) {
                    selectedVendorInDialog = picked
                    refreshVendorFieldsFor(picked)
                }
            }

            btnTvPasteUrl.setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
                if (!text.isNullOrEmpty()) {
                    etTvStreamUrl.setText(text)
                    toast("Pasted URL from clipboard")
                } else {
                    toast("Clipboard is empty")
                }
            }
        } else {
            llTvConfig.visibility = View.GONE
        }

        refreshVendorFieldsFor(selectedVendorInDialog)

        view.findViewById<Chip>(R.id.chipSettingsUaAuto).setOnClickListener {
            etUa.setText(TestConfig.AUTO_USER_AGENT)
        }
        view.findViewById<Chip>(R.id.chipSettingsUaTiviMate).setOnClickListener {
            etUa.setText("TiviMate/4.7.0 (Android)")
        }
        view.findViewById<Chip>(R.id.chipSettingsUaSmarters).setOnClickListener {
            etUa.setText("IPTVSmartersPro")
        }
        view.findViewById<Chip>(R.id.chipSettingsUaLavf).setOnClickListener {
            etUa.setText("Lavf/60.3.100")
        }
        view.findViewById<Chip>(R.id.chipSettingsUaVlc).setOnClickListener {
            etUa.setText("VLC/3.0.20 LibVLC/3.0.20")
        }

        val dialogTitle = if (isTvMode) "Config & Settings" else "Advanced Settings"
        var settingsDialog: AlertDialog? = null

        btnTvImportConf.setOnClickListener {
            settingsDialog?.dismiss()
            launchWireGuardFilePicker()
        }

        settingsDialog = themedDialog(dialogTitle, R.drawable.ic_settings)
            .setView(view)
            .setPositiveButton("Save") { _, _ ->
                prefs.userAgent = etUa.text?.toString().orEmpty()
                prefs.channelFilter = etFilter.text?.toString().orEmpty()
                prefs.smartTestOrder = swSmartOrder.isChecked
                prefs.stopOnFirstWorking = swStop.isChecked
                prefs.streamSampleBytes = when (chipGroupSample.checkedChipId) {
                    R.id.chipSettingsSample2m -> TestConfig.SAMPLE_2_MB
                    R.id.chipSettingsSample1m -> TestConfig.SAMPLE_1_MB
                    R.id.chipSettingsSample512k -> TestConfig.SAMPLE_512_KB
                    else -> TestConfig.SAMPLE_96_KB
                }

                if (isTvMode) {
                    val newUrl = etTvStreamUrl.text?.toString()?.trim().orEmpty()
                    prefs.m3uUrl = newUrl
                    binding.etM3uUrl.setText(newUrl)

                    val rawKeyInput = etTvWgKey.text?.toString().orEmpty().trim()
                    if (WireGuardConfParser.looksLikeConf(rawKeyInput)) {
                        val parsed = WireGuardConfParser.parseConf(rawKeyInput, "TV Config")
                        if (parsed != null) {
                            applyImportedConfigs(listOf(parsed), sourceNote = "TV config")
                            updateAdvancedSummaryUi()
                            renderTvDashboard(TestRunnerRepository.snapshot.value)
                            return@setPositiveButton
                        }
                    }

                    if (selectedVendorInDialog != VpnVendor.CUSTOM) {
                        prefs.setPrivateKey(selectedVendorInDialog, rawKeyInput)
                    }
                    if (selectedVendorInDialog.requiresAccountAddress) {
                        prefs.setInterfaceAddress(selectedVendorInDialog, etAddr.text?.toString().orEmpty())
                    }

                    if (selectedVendorInDialog != currentVendor) {
                        selectVendor(selectedVendorInDialog, savePrevious = false, forceRefreshApi = true)
                    } else {
                        suppressKeyTextWatcher = true
                        binding.etWgPrivateKey.setText(prefs.getPrivateKey(currentVendor))
                        suppressKeyTextWatcher = false
                        updateVendorStatusLabel()
                        updateLocationsSummaryUi()
                    }
                    updateAdvancedSummaryUi()
                    renderTvDashboard(TestRunnerRepository.snapshot.value)
                    toast("TV config saved")
                } else {
                    if (currentVendor.requiresAccountAddress) {
                        prefs.setInterfaceAddress(currentVendor, etAddr.text?.toString().orEmpty())
                    }
                    updateAdvancedSummaryUi()
                    updateVendorStatusLabel()
                }
            }
            .setNeutralButton("Cancel", null)
            .create()

        settingsDialog.show()
    }

    private fun updateAdvancedSummaryUi() {
        val uaLabel = prefs.userAgent.substringBefore('/').substringBefore(' ').take(18)
        val filterPart = prefs.channelFilter.takeIf { it.isNotBlank() }?.let { " • Filter: $it" } ?: ""
        val samplePart = TestConfig.formatSampleSizeLabel(prefs.streamSampleBytes)
        val orderPart = if (prefs.smartTestOrder) " • Smart order" else ""
        val modePart = if (prefs.stopOnFirstWorking) "Stop on first" else "Test all"
        binding.tvAdvancedSummary.text = "UA: $uaLabel$filterPart • $samplePart$orderPart • $modePart • Tap ⚙"
    }

    private fun selectVendor(vendor: VpnVendor, savePrevious: Boolean, forceRefreshApi: Boolean) {
        if (savePrevious && !isTvMode && currentVendor != VpnVendor.CUSTOM) {
            prefs.setPrivateKey(currentVendor, binding.etWgPrivateKey.text?.toString().orEmpty())
        }
        currentVendor = vendor
        prefs.selectedVendor = vendor

        suppressKeyTextWatcher = true
        binding.etWgPrivateKey.setText(prefs.getPrivateKey(vendor))
        suppressKeyTextWatcher = false

        binding.tilWgPrivateKey.visibility = if (vendor == VpnVendor.CUSTOM) View.GONE else View.VISIBLE
        binding.tilWgPrivateKey.hint = "${vendor.displayName} WireGuard Key or .conf"

        updateVendorStatusLabel()
        loadAndRefreshVendorCatalog(vendor, forceRefresh = forceRefreshApi, showToastOnSuccess = false)
    }

    private fun launchWireGuardFilePicker() {
        try {
            pickWireGuardFiles.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            toast("No file picker on this device. Paste your WireGuard key or .conf directly into the text box.")
        }
    }

    private fun openExternalUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            copyToClipboard("Setup URL", url)
            toast("No browser found on this device — URL copied to clipboard.")
        }
    }

    private fun showVendorSetupGuideDialog(vendor: VpnVendor) {
        val guide = VendorSetupGuides.guideFor(vendor)
        themedDialog(guide.title, R.drawable.ic_help)
            .setMessage(guide.steps)
            .setNeutralButton("Close", null)
            .setNegativeButton("All Vendors") { _, _ ->
                themedDialog("WireGuard Setup — All VPN Vendors", R.drawable.ic_help)
                    .setMessage(VendorSetupGuides.allVendorsOverview())
                    .setNeutralButton("Close", null)
                    .setPositiveButton("Copy Guide") { _, _ ->
                        copyToClipboard("VPN Setup Guides", VendorSetupGuides.allVendorsOverview())
                    }
                    .create()
                    .showWithTvFocus(AlertDialog.BUTTON_NEUTRAL)
            }
            .setPositiveButton("Open Portal") { _, _ ->
                openExternalUrl(guide.url)
            }
            .create()
            .showWithTvFocus(AlertDialog.BUTTON_POSITIVE)
    }

    private fun importWireGuardFiles(uris: List<Uri>) {
        val parsedList = mutableListOf<ParsedWireGuardConf>()
        for (uri in uris) {
            val fileName = resolveFileName(uri)
            try {
                contentResolver.openInputStream(uri)?.use { stream ->
                    if (fileName.endsWith(".zip", ignoreCase = true)) {
                        parsedList.addAll(WireGuardConfParser.parseZipArchive(stream))
                    } else {
                        val text = stream.bufferedReader().use { it.readText() }
                        WireGuardConfParser.parseConf(text, fileName)?.let { parsedList.add(it) }
                    }
                }
            } catch (e: Exception) {
                toast("Failed reading $fileName: ${e.message}")
            }
        }

        if (parsedList.isEmpty()) {
            toast("No valid WireGuard .conf files found.")
            return
        }
        applyImportedConfigs(parsedList, sourceNote = "${parsedList.size} file(s)")
    }

    private fun applyImportedConfigs(parsedList: List<ParsedWireGuardConf>, sourceNote: String) {
        if (parsedList.size == 1) {
            val conf = parsedList.first()
            val detected = conf.detectedVendor
            if (detected.hasLiveApi) {
                conf.privateKey?.let { prefs.setPrivateKey(detected, it) }
                conf.address?.takeIf { it.isNotBlank() }?.let { prefs.setInterfaceAddress(detected, it) }
                conf.dns?.takeIf { it.isNotBlank() }?.let { prefs.setInterfaceDns(detected, it) }
                prefs.setSelectAllLocations(detected, true)
                prefs.setSelectedServerIds(detected, emptySet())
                selectVendor(detected, savePrevious = false, forceRefreshApi = true)
                toast("Detected ${detected.displayName} from $sourceNote — loading live locations!")
                return
            }
        }

        val customServers = parsedList.mapNotNull { WireGuardConfParser.toCustomVpnServer(it) }
        if (customServers.isEmpty()) {
            toast("Parsed config(s), but missing PublicKey or Endpoint.")
            return
        }

        val existing = catalog.loadCachedServers(this, VpnVendor.CUSTOM)
        val mergedById = LinkedHashMap<String, VpnServer>()
        existing.forEach { mergedById[it.id] = it }
        customServers.forEach { mergedById[it.id] = it }

        catalog.saveCustomServers(this, mergedById.values.toList())
        prefs.setSelectAllLocations(VpnVendor.CUSTOM, true)
        prefs.setSelectedServerIds(VpnVendor.CUSTOM, emptySet())
        selectVendor(VpnVendor.CUSTOM, savePrevious = false, forceRefreshApi = false)
        toast("Imported ${customServers.size} custom WireGuard location(s)")
    }

    private fun resolveFileName(uri: Uri): String {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            } ?: uri.lastPathSegment ?: "imported.conf"
        } catch (_: Exception) {
            uri.lastPathSegment ?: "imported.conf"
        }
    }

    private fun loadAndRefreshVendorCatalog(
        vendor: VpnVendor,
        forceRefresh: Boolean,
        showToastOnSuccess: Boolean,
        onLoaded: ((List<VpnServer>) -> Unit)? = null
    ) {
        val cached = catalog.loadCachedServers(this, vendor)
        if (vendor == currentVendor) {
            availableServers = cached
            updateLocationsSummaryUi()
        }

        if (!vendor.hasLiveApi) {
            onLoaded?.invoke(cached)
            return
        }

        if (cached.isEmpty() && vendor == currentVendor) {
            binding.tvLocationsSummary.text = "${vendor.displayName} • Loading locations..."
        }

        lifecycleScope.launch {
            try {
                val fresh = catalog.fetchServers(vendor, this@MainActivity, forceRefresh = forceRefresh || cached.isEmpty())
                if (vendor == currentVendor) {
                    availableServers = fresh
                    updateLocationsSummaryUi()
                }
                onLoaded?.invoke(fresh)
                if (showToastOnSuccess) {
                    val countries = fresh.map { it.country.lowercase() }.distinct().size
                    toast("Updated ${vendor.displayName}: ${fresh.size} locations ($countries countries)")
                }
            } catch (e: Exception) {
                if (vendor == currentVendor && availableServers.isEmpty()) {
                    binding.tvLocationsSummary.text = "${vendor.displayName} • Load failed (${e.message})"
                } else if (showToastOnSuccess) {
                    toast("Refresh failed; showing cached list")
                }
                onLoaded?.invoke(cached)
            }
        }
    }

    private fun updateLocationsSummaryUi() {
        val total = availableServers.size
        val countries = availableServers.map { it.country.lowercase() }.distinct().size
        val vendorName = currentVendor.displayName

        if (total == 0) {
            binding.tvLocationsSummary.text = if (currentVendor == VpnVendor.CUSTOM) {
                "Custom • No .conf / .zip imported yet"
            } else {
                "$vendorName • All live locations"
            }
            binding.tvLocationsUpdated.text = if (currentVendor == VpnVendor.CUSTOM) {
                "Tap Import .conf to load Proton, Windscribe, AirVPN, or custom configs"
            } else {
                "Tap to switch VPN vendor or choose locations"
            }
            if (!TestRunnerRepository.snapshot.value.isRunning) {
                binding.btnStartStop.text = "Start Auto-Test"
            }
            updateQuickFilterButtons()
            val snap = TestRunnerRepository.snapshot.value
            if (isTvMode) renderTvDashboard(snap) else renderPhoneWorldMap(snap)
            return
        }

        val selectAll = prefs.isSelectAllLocations(currentVendor)
        val activeSelected = getSelectedServers()
        if (selectAll) {
            activeQuickFilter = LocationRegionFilter.ALL
        }

        binding.tvLocationsSummary.text = if (selectAll) {
            if (currentVendor == VpnVendor.CUSTOM) {
                "Custom • All $total imported configs"
            } else {
                "$vendorName • All $total locations ($countries countries)"
            }
        } else {
            "$vendorName • ${activeSelected.size} / $total selected"
        }

        val updatedMs = prefs.getCatalogUpdatedAtMs(currentVendor)
        binding.tvLocationsUpdated.text = if (updatedMs > 0L) {
            val fmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
            "Synced ${fmt.format(Date(updatedMs))} • Tap to change vendor or filter"
        } else {
            "Tap to change vendor or select locations"
        }

        if (!TestRunnerRepository.snapshot.value.isRunning) {
            val count = if (selectAll) total else activeSelected.size
            binding.btnStartStop.text = "Start Test ($count)"
        }
        updateQuickFilterButtons()
        val snap = TestRunnerRepository.snapshot.value
        if (isTvMode) renderTvDashboard(snap) else renderPhoneWorldMap(snap)
    }

    private fun updateVendorStatusLabel() {
        val snap = TestRunnerRepository.snapshot.value
        if (snap.connectedWireGuardServer != null) {
            binding.tvWgStatus.text = "Connected: ${snap.connectedWireGuardServer}"
            binding.tvWgStatus.setTextColor(ContextCompat.getColor(this, R.color.status_pass))
            binding.btnDisconnectWg.visibility = View.VISIBLE
            return
        }
        binding.btnDisconnectWg.visibility = View.GONE

        val statusText: String
        val colorRes: Int
        if (currentVendor == VpnVendor.CUSTOM) {
            val count = availableServers.size
            statusText = if (count > 0) "$count custom config(s) ready" else "Import .conf or .zip"
            colorRes = if (count > 0) R.color.surfshark_teal else R.color.text_secondary
        } else {
            val hasKey = WireGuardConfParser.isRawPrivateKey(binding.etWgPrivateKey.text?.toString().orEmpty())
            val hasAddr = !currentVendor.requiresAccountAddress ||
                prefs.getInterfaceAddress(currentVendor).isNotBlank()
            statusText = when {
                hasKey && hasAddr -> "${currentVendor.displayName} key ready"
                hasKey && !hasAddr -> "Import 1 ${currentVendor.displayName} .conf for IP"
                else -> "Import .conf or paste key"
            }
            colorRes = if (hasKey && hasAddr) R.color.surfshark_teal else R.color.text_secondary
        }
        binding.tvWgStatus.text = statusText
        binding.tvWgStatus.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    private fun getSelectedServers(): List<VpnServer> {
        if (prefs.isSelectAllLocations(currentVendor)) return availableServers
        val chosen = prefs.getSelectedServerIds(currentVendor)
        return availableServers.filter { chosen.contains(it.id) }
    }

    /**
     * Unified dialog for switching VPN vendor, refreshing live server catalogs, applying region
     * presets, and searching/selecting specific locations.
     */
    private fun openVendorAndLocationsDialog() {
        savePrefsFromInputs()
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_location_picker, null)
        val chipGroupVendor = view.findViewById<ChipGroup>(R.id.chipGroupPickerVendor)
        val chipGroupRegion = view.findViewById<ChipGroup>(R.id.chipGroupPickerRegion)
        val chipLastWorked = view.findViewById<Chip>(R.id.chipPickerLastWorked)
        val btnRefresh = view.findViewById<MaterialButton>(R.id.btnPickerRefresh)
        val etSearch = view.findViewById<TextInputEditText>(R.id.etSearchLocations)
        val tvCount = view.findViewById<TextView>(R.id.tvPickerCount)
        val btnSelectOnlyShown = view.findViewById<MaterialButton>(R.id.btnPickerSelectOnlyShown)
        val btnAddShown = view.findViewById<MaterialButton>(R.id.btnPickerAddShown)
        val btnClearAll = view.findViewById<MaterialButton>(R.id.btnPickerClear)
        val rv = view.findViewById<RecyclerView>(R.id.rvLocationPicker)

        rv.layoutManager = LinearLayoutManager(this)

        var dialogVendor = currentVendor
        var dialogServers: List<VpnServer> = availableServers
        var workingSelection = mutableSetOf<String>()
        var pickerAdapter: LocationPickerAdapter? = null
        var suppressRegionEvent = false

        fun updateCountLabel() {
            if (dialogServers.isEmpty()) {
                tvCount.text = if (dialogVendor == VpnVendor.CUSTOM) {
                    "No custom .conf imported"
                } else {
                    "Loading ${dialogVendor.displayName}..."
                }
                return
            }
            val shown = pickerAdapter?.visibleCount() ?: dialogServers.size
            tvCount.text = if (shown != dialogServers.size) {
                "Showing $shown • ${workingSelection.size} / ${dialogServers.size} selected"
            } else {
                "${workingSelection.size} / ${dialogServers.size} selected"
            }
        }

        fun bindServers(servers: List<VpnServer>) {
            dialogServers = servers
            val lastWorkedIds = prefs.getLastWorkedServerIds(dialogVendor)
            workingSelection = if (prefs.isSelectAllLocations(dialogVendor)) {
                servers.map { it.id }.toMutableSet()
            } else {
                prefs.getSelectedServerIds(dialogVendor).filter { id -> servers.any { it.id == id } }.toMutableSet()
            }
            pickerAdapter = LocationPickerAdapter(
                allServers = servers,
                selectedIds = workingSelection,
                lastWorkedIds = lastWorkedIds,
                onSelectionChanged = { updateCountLabel() }
            )
            rv.adapter = pickerAdapter
            val workedCount = pickerAdapter?.filterState?.lastWorkedMatchCount() ?: 0
            chipLastWorked.text = if (workedCount > 0) "Last Worked ($workedCount)" else "Last Worked"
            suppressRegionEvent = true
            chipGroupRegion.check(R.id.chipPickerAll)
            suppressRegionEvent = false
            val q = etSearch.text?.toString().orEmpty()
            if (q.isNotBlank()) pickerAdapter?.filter(q)
            updateCountLabel()
        }

        fun loadDialogVendor(vendor: VpnVendor, forceRefresh: Boolean) {
            dialogVendor = vendor
            btnRefresh.text = if (vendor == VpnVendor.CUSTOM) "Import" else "Refresh"
            val cached = catalog.loadCachedServers(this, vendor)
            bindServers(cached)
            if (vendor.hasLiveApi && (forceRefresh || cached.isEmpty())) {
                tvCount.text = "Fetching ${vendor.displayName} servers..."
                lifecycleScope.launch {
                    try {
                        val fresh = catalog.fetchServers(vendor, this@MainActivity, forceRefresh = true)
                        if (dialogVendor == vendor) {
                            bindServers(fresh)
                        }
                    } catch (e: Exception) {
                        if (dialogVendor == vendor) {
                            tvCount.text = "Fetch failed: ${e.message}"
                        }
                    }
                }
            }
        }

        val initialChipId = when (dialogVendor) {
            VpnVendor.SURFSHARK -> R.id.chipPickerSurfshark
            VpnVendor.NORDVPN -> R.id.chipPickerNord
            VpnVendor.MULLVAD -> R.id.chipPickerMullvad
            VpnVendor.IVPN -> R.id.chipPickerIvpn
            VpnVendor.CUSTOM -> R.id.chipPickerCustom
        }
        chipGroupVendor.check(initialChipId)
        bindServers(availableServers)

        chipGroupVendor.setOnCheckedStateChangeListener { _, checkedIds ->
            val picked = when (checkedIds.firstOrNull()) {
                R.id.chipPickerSurfshark -> VpnVendor.SURFSHARK
                R.id.chipPickerNord -> VpnVendor.NORDVPN
                R.id.chipPickerMullvad -> VpnVendor.MULLVAD
                R.id.chipPickerIvpn -> VpnVendor.IVPN
                R.id.chipPickerCustom -> VpnVendor.CUSTOM
                else -> return@setOnCheckedStateChangeListener
            }
            if (picked != dialogVendor) {
                loadDialogVendor(picked, forceRefresh = false)
            }
        }

        chipGroupRegion.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressRegionEvent) return@setOnCheckedStateChangeListener
            val regionFilter = when (checkedIds.firstOrNull()) {
                R.id.chipPickerAll -> LocationRegionFilter.ALL
                R.id.chipPickerLastWorked -> LocationRegionFilter.LAST_WORKED
                R.id.chipPickerOnePerCountry -> LocationRegionFilter.ONE_PER_COUNTRY
                R.id.chipPickerEurope -> LocationRegionFilter.EUROPE
                R.id.chipPickerMeAfrica -> LocationRegionFilter.ME_AFRICA
                R.id.chipPickerAmericas -> LocationRegionFilter.AMERICAS
                R.id.chipPickerAsia -> LocationRegionFilter.ASIA_PACIFIC
                else -> LocationRegionFilter.ALL
            }
            pickerAdapter?.setRegionFilter(regionFilter, replaceSelectionWithMatches = true)
            if ((pickerAdapter?.visibleCount() ?: 0) == 0 && dialogServers.isNotEmpty()) {
                if (regionFilter == LocationRegionFilter.LAST_WORKED) {
                    toast("No working locations recorded yet for ${dialogVendor.displayName}. Run a test first.")
                } else {
                    toast("No ${dialogVendor.displayName} locations match this filter")
                }
            }
        }

        btnRefresh.setOnClickListener {
            if (dialogVendor == VpnVendor.CUSTOM) {
                launchWireGuardFilePicker()
            } else {
                loadDialogVendor(dialogVendor, forceRefresh = true)
            }
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                pickerAdapter?.filter(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        btnSelectOnlyShown.setOnClickListener {
            pickerAdapter?.selectOnlyVisible()
        }
        btnAddShown.setOnClickListener {
            pickerAdapter?.addVisibleToSelection()
        }
        btnClearAll.setOnClickListener {
            pickerAdapter?.clearAllSelection()
        }

        themedDialog("VPN Provider & Locations")
            .setView(view)
            .setPositiveButton("Apply") { _, _ ->
                if (dialogServers.isNotEmpty() && workingSelection.size == dialogServers.size) {
                    prefs.setSelectAllLocations(dialogVendor, true)
                    prefs.setSelectedServerIds(dialogVendor, emptySet())
                    activeQuickFilter = LocationRegionFilter.ALL
                } else {
                    prefs.setSelectAllLocations(dialogVendor, false)
                    prefs.setSelectedServerIds(dialogVendor, workingSelection.toSet())
                    activeQuickFilter = null
                }
                if (dialogVendor != currentVendor) {
                    selectVendor(dialogVendor, savePrevious = true, forceRefreshApi = false)
                } else {
                    availableServers = dialogServers
                    updateLocationsSummaryUi()
                }
            }
            .setNeutralButton("Cancel", null)
            .show()
    }

    private fun restorePrefs() {
        binding.etM3uUrl.setText(prefs.m3uUrl)
        updateAdvancedSummaryUi()
        if (isTvMode) {
            renderTvDashboard(TestRunnerRepository.snapshot.value)
        }
    }

    private fun savePrefsFromInputs() {
        if (isTvMode) return
        if (currentVendor != VpnVendor.CUSTOM) {
            prefs.setPrivateKey(currentVendor, binding.etWgPrivateKey.text?.toString().orEmpty())
        }
        prefs.m3uUrl = binding.etM3uUrl.text?.toString().orEmpty()
    }

    private fun observeRunnerState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                TestRunnerRepository.snapshot.collect { snap ->
                    binding.tvRunnerStatus.text = snap.statusMessage

                    val tealColor = ContextCompat.getColor(this@MainActivity, R.color.surfshark_teal)
                    val stopRedColor = Color.parseColor("#DC2626")
                    if (snap.isRunning) {
                        binding.btnStartStop.text = if (snap.totalLocations > 0) {
                            "Stop (${snap.currentIndex}/${snap.totalLocations})"
                        } else {
                            "Starting\u2026 (Tap to Stop)"
                        }
                        binding.btnStartStop.backgroundTintList = ColorStateList.valueOf(stopRedColor)
                        binding.btnStartStop.setTextColor(Color.WHITE)
                        binding.btnTestCurrent.visibility = View.GONE
                        binding.btnPauseResume.visibility = if (snap.totalLocations > 0) View.VISIBLE else View.GONE
                        binding.btnPauseResume.text = if (snap.isPaused) "Resume" else "Pause"
                        val pauseColor = if (snap.isPaused) Color.parseColor("#34D399") else Color.parseColor("#FBBF24")
                        binding.btnPauseResume.setTextColor(pauseColor)
                        binding.btnPauseResume.strokeColor = ColorStateList.valueOf(pauseColor)
                    } else {
                        binding.btnStartStop.backgroundTintList = ColorStateList.valueOf(tealColor)
                        binding.btnStartStop.setTextColor(Color.parseColor("#041F20"))
                        binding.btnTestCurrent.visibility = View.VISIBLE
                        binding.btnPauseResume.visibility = View.GONE
                        updateLocationsSummaryUi()
                    }
                    binding.btnTestCurrent.isEnabled = !snap.isRunning
                    updateVendorStatusLabel()
                    applyPhoneSetupCollapse(snap.isRunning)

                    if (snap.isRunning) {
                        binding.progressRunner.visibility = View.VISIBLE
                        if (snap.totalLocations > 0) {
                            binding.progressRunner.isIndeterminate = false
                            binding.progressRunner.max = snap.totalLocations
                            binding.progressRunner.progress = snap.currentIndex
                        } else {
                            binding.progressRunner.isIndeterminate = true
                        }
                        val etaText = if (snap.isPaused) {
                            "\u23F8 Paused"
                        } else {
                            RunEtaTracker.formatEtaShort(snap.etaRemainingMs)
                        }
                        if (etaText.isNotBlank()) {
                            binding.tvRunnerEta.visibility = View.VISIBLE
                            binding.tvRunnerEta.text = etaText
                            binding.tvRunnerEta.setTextColor(
                                if (snap.isPaused) Color.parseColor("#FBBF24")
                                else ContextCompat.getColor(this@MainActivity, R.color.surfshark_teal)
                            )
                        } else {
                            binding.tvRunnerEta.visibility = View.GONE
                        }
                    } else {
                        binding.progressRunner.visibility = View.GONE
                        binding.tvRunnerEta.visibility = View.GONE
                    }

                    renderResults(snap)
                }
            }
        }
    }

    private fun renderResults(snap: RunnerSnapshot) {
        val passCount = snap.results.count { it.status == TestStatus.PASS }
        val testedCount = snap.results.count {
            it.status != TestStatus.PENDING &&
                it.status != TestStatus.CONNECTING_VPN &&
                it.status != TestStatus.TESTING_STREAM
        }

        val headerText = if (snap.results.isEmpty()) {
            "Results"
        } else {
            "Results ($passCount working • $testedCount/${snap.results.size})"
        }
        binding.tvResultsHeader.text = headerText
        binding.chipFilterWorking.text = if (passCount > 0) "Working Only ($passCount)" else "Working Only"

        renderWorkingComparison(snap)

        val bestRankMap: Map<String, Int> = if (comparisonSortMode == ComparisonSortMode.BEST_OVERALL) {
            WorkingComparisonHelper.buildForGraph(snap.results, ComparisonSortMode.BEST_OVERALL)
                ?.rows
                ?.associate { (it.server?.id ?: it.location) to it.rank }
                .orEmpty()
        } else {
            emptyMap()
        }

        val passComparator = when (comparisonSortMode) {
            ComparisonSortMode.BEST_OVERALL ->
                compareBy<LocationTestResult> { res ->
                    bestRankMap[res.server?.id ?: res.location] ?: Int.MAX_VALUE
                }
                    .thenBy { it.check?.streamTtfbMs ?: Long.MAX_VALUE }
                    .thenByDescending { it.check?.streamSpeedKbps ?: 0 }
            ComparisonSortMode.LOWEST_LATENCY ->
                compareBy<LocationTestResult> { it.check?.streamTtfbMs ?: Long.MAX_VALUE }
                    .thenByDescending { it.check?.streamSpeedKbps ?: 0 }
            ComparisonSortMode.HIGHEST_SPEED ->
                compareByDescending<LocationTestResult> { it.check?.streamSpeedKbps ?: 0 }
                    .thenBy { it.check?.streamTtfbMs ?: Long.MAX_VALUE }
            ComparisonSortMode.LOWEST_LOAD ->
                compareBy<LocationTestResult> { res ->
                    res.server?.let { srv ->
                        if (srv.vendor == VpnVendor.CUSTOM && srv.load <= 0) Int.MAX_VALUE else srv.load
                    } ?: Int.MAX_VALUE
                }
                    .thenBy { it.check?.streamTtfbMs ?: Long.MAX_VALUE }
                    .thenByDescending { it.check?.streamSpeedKbps ?: 0 }
        }

        val baseList = if (showWorkingOnly) {
            snap.results
                .filter { it.status == TestStatus.PASS }
                .sortedWith(passComparator)
        } else {
            snap.results.sortedWith(
                compareBy<LocationTestResult> {
                    when (it.status) {
                        TestStatus.CONNECTING_VPN, TestStatus.TESTING_STREAM -> 0
                        TestStatus.PASS -> 1
                        TestStatus.PLAYLIST_ONLY_OK -> 2
                        TestStatus.FAIL -> 3
                        TestStatus.VPN_ERROR -> 4
                        else -> 5
                    }
                }.thenComparing { a, b ->
                    if (a.status == TestStatus.PASS && b.status == TestStatus.PASS) {
                        passComparator.compare(a, b)
                    } else {
                        0
                    }
                }
            )
        }
        adapter.submitList(baseList)

        if (isTvMode) {
            renderTvDashboard(snap)
        } else {
            renderPhoneWorldMap(snap)
        }
    }

    private fun resolveFilteredDisplayResults(
        snap: RunnerSnapshot,
        selectedServers: List<VpnServer>
    ): List<LocationTestResult> {
        if (snap.isRunning && snap.results.isNotEmpty()) {
            return snap.results
        }
        if (selectedServers.isNotEmpty()) {
            val byServerId = HashMap<String, LocationTestResult>(snap.results.size)
            val byLocation = HashMap<String, LocationTestResult>(snap.results.size)
            for (res in snap.results) {
                res.server?.id?.lowercase()?.let { byServerId[it] = res }
                byLocation[res.location.lowercase()] = res
            }
            return selectedServers.map { srv ->
                byServerId[srv.id.lowercase()]
                    ?: byLocation[srv.displayName().lowercase()]
                    ?: LocationTestResult(
                        location = srv.displayName(),
                        server = srv,
                        status = TestStatus.PENDING
                    )
            }
        }
        return snap.results
    }

    private fun activeMapRegionLabel(selectedServers: List<VpnServer>): String? = when (activeQuickFilter) {
        LocationRegionFilter.EUROPE -> "Europe"
        LocationRegionFilter.AMERICAS -> "Americas"
        LocationRegionFilter.ASIA_PACIFIC -> "Asia-Pacific"
        LocationRegionFilter.ME_AFRICA -> "ME & Africa"
        LocationRegionFilter.LAST_WORKED -> "Last Worked"
        LocationRegionFilter.ONE_PER_COUNTRY -> "1 / Country"
        LocationRegionFilter.ALL -> null
        null -> if (availableServers.isNotEmpty() && selectedServers.size < availableServers.size) {
            "${selectedServers.size} Filtered"
        } else {
            null
        }
    }

    private fun renderPhoneWorldMap(snap: RunnerSnapshot) {
        if (isTvMode) return
        val selectedServers = getSelectedServers()
        val displayResults = resolveFilteredDisplayResults(snap, selectedServers)
        val hasLocations = displayResults.isNotEmpty()
        binding.cardPhoneWorldMap.visibility = if (hasLocations) View.VISIBLE else View.GONE
        if (!hasLocations) return

        val pins = GeoLocationLookup.buildPinsFromResults(displayResults)
        val regionLabel = if (snap.isRunning) null else activeMapRegionLabel(selectedServers)
        val testingCount = pins.count { it.status == MapPinStatus.TESTING }
        val workingCount = pins.count { it.status == MapPinStatus.WORKING }
        val queuedCount = pins.count { it.status == MapPinStatus.QUEUED }
        val failedCount = pins.count { it.status == MapPinStatus.FAILED }

        binding.tvPhoneMapTitle.text = if (!isPhoneMapExpanded) {
            "Global Test Map  •  $workingCount working, $queuedCount queued"
        } else if (snap.isRunning) {
            "Global Test Map  •  Live"
        } else if (!regionLabel.isNullOrBlank()) {
            "Global Test Map ($regionLabel • ${pins.size})"
        } else {
            "Global Test Map (${pins.size} locations)"
        }

        binding.llPhoneMapContent.visibility = if (isPhoneMapExpanded) View.VISIBLE else View.GONE
        binding.tvPhoneMapToggle.text = if (isPhoneMapExpanded) "Hide \u25B4" else "Show \u25BE"

        if (isPhoneMapExpanded) {
            binding.phoneWorldMapView.setPins(pins, regionLabel = regionLabel)
            binding.tvPhoneMapLegendTesting.text = "\u25CF Test: $testingCount"
            binding.tvPhoneMapLegendWorking.text = "\u25CF Work: $workingCount"
            binding.tvPhoneMapLegendQueued.text = "\u25CF Queue: $queuedCount"
            binding.tvPhoneMapLegendFailed.text = "\u25CF Fail: $failedCount"
        }
    }

    private fun renderTvDashboard(snap: RunnerSnapshot) {
        if (!isTvMode) return
        val tv = binding.tvDashboard

        val selectedServers = getSelectedServers()
        val hasUrl = prefs.m3uUrl.isNotBlank()
        val hasKey = currentVendor == VpnVendor.CUSTOM && availableServers.isNotEmpty() ||
            (currentVendor != VpnVendor.CUSTOM && WireGuardConfParser.isRawPrivateKey(prefs.getPrivateKey(currentVendor)))

        if (!hasUrl || !hasKey) {
            tv.tvTvConfigSummary.text = "Get Config from Phone — or press here / ⚙ to enter key & URL"
            tv.tvTvConfigDetail.text = buildString {
                append(if (hasKey) "✓ ${currentVendor.displayName} key ready" else "⚠ Missing VPN key")
                append("  •  ")
                append(if (hasUrl) "✓ Stream URL ready" else "⚠ Missing Stream URL")
            }
        } else {
            val streamHost = try {
                Uri.parse(prefs.m3uUrl).host?.takeIf { it.isNotBlank() } ?: "Stream ready"
            } catch (_: Exception) {
                "Stream ready"
            }
            tv.tvTvConfigSummary.text =
                "${currentVendor.displayName} • ${selectedServers.size} / ${availableServers.size} locations selected • $streamHost"
            tv.tvTvConfigDetail.text = if (snap.connectedWireGuardServer != null) {
                "\u2713 Connected: ${snap.connectedWireGuardServer}"
            } else {
                val orderTag = if (prefs.smartTestOrder) "Smart order" else "A–Z order"
                "UA: ${prefs.userAgent} • ${TestConfig.formatSampleSizeLabel(prefs.streamSampleBytes)} • $orderTag • Press here / ⚙"
            }
        }

        val teal = ContextCompat.getColor(this, R.color.surfshark_teal)
        val darkBg = ContextCompat.getColor(this, R.color.surface_dark)
        val onPrimary = Color.parseColor("#041F20")
        val stopRed = Color.parseColor("#DC2626")
        val stopRedFocused = Color.parseColor("#EF4444")

        if (snap.isRunning) {
            tv.btnTvStartStop.text = if (snap.totalLocations > 0) {
                "Stop (${snap.currentIndex}/${snap.totalLocations})"
            } else {
                "Starting\u2026 (Stop)"
            }
            TvFocusStyler.styleActionButton(
                button = tv.btnTvStartStop,
                isPrimaryFilled = true,
                restingStrokeColor = stopRed,
                restingFillColor = stopRed,
                restingTextColor = Color.WHITE,
                focusedFillColor = stopRedFocused
            )
            tv.btnTvPauseResume.visibility = if (snap.totalLocations > 0) View.VISIBLE else View.GONE
            tv.btnTvPauseResume.text = if (snap.isPaused) "Resume" else "Pause"
            val accent = if (snap.isPaused) Color.parseColor("#34D399") else Color.parseColor("#FBBF24")
            TvFocusStyler.styleActionButton(
                button = tv.btnTvPauseResume,
                isPrimaryFilled = false,
                restingStrokeColor = accent,
                restingFillColor = darkBg,
                restingTextColor = accent
            )
        } else {
            val count = selectedServers.size
            tv.btnTvStartStop.text = if (count > 0) "Start Test ($count)" else "Start Test"
            TvFocusStyler.styleActionButton(
                button = tv.btnTvStartStop,
                isPrimaryFilled = true,
                restingStrokeColor = teal,
                restingFillColor = teal,
                restingTextColor = onPrimary
            )
            tv.btnTvPauseResume.visibility = View.GONE
        }
        tv.btnTvTestCurrent.visibility = if (snap.isRunning) View.GONE else View.VISIBLE
        tv.btnTvTestCurrent.isEnabled = !snap.isRunning
        tv.btnTvDisconnect.visibility = if (snap.connectedWireGuardServer != null) View.VISIBLE else View.GONE

        tv.tvTvRunnerStatus.text = snap.statusMessage
        if (snap.isRunning) {
            tv.progressTvRunner.visibility = View.VISIBLE
            if (snap.totalLocations > 0) {
                tv.progressTvRunner.isIndeterminate = false
                tv.progressTvRunner.max = snap.totalLocations
                tv.progressTvRunner.progress = snap.currentIndex
            } else {
                tv.progressTvRunner.isIndeterminate = true
            }
            val etaText = if (snap.isPaused) {
                "\u23F8 Paused"
            } else {
                RunEtaTracker.formatEtaShort(snap.etaRemainingMs)
            }
            if (etaText.isNotBlank()) {
                tv.tvTvRunnerEta.visibility = View.VISIBLE
                tv.tvTvRunnerEta.text = etaText
                tv.tvTvRunnerEta.setTextColor(
                    if (snap.isPaused) Color.parseColor("#FBBF24")
                    else ContextCompat.getColor(this, R.color.surfshark_teal)
                )
            } else {
                tv.tvTvRunnerEta.visibility = View.GONE
            }
        } else {
            tv.progressTvRunner.visibility = View.GONE
            tv.tvTvRunnerEta.visibility = View.GONE
        }

        // Earth Map pins always reflect active filter (preserving test outcomes for filtered locations) and auto-zoom smoothly
        val displayResults = resolveFilteredDisplayResults(snap, selectedServers)
        val regionLabel = if (snap.isRunning) null else activeMapRegionLabel(selectedServers)
        val pins = GeoLocationLookup.buildPinsFromResults(displayResults)
        tv.worldMapView.setPins(pins, regionLabel = regionLabel)

        val testingCount = pins.count { it.status == MapPinStatus.TESTING }
        val workingCount = pins.count { it.status == MapPinStatus.WORKING }
        val queuedCount = pins.count { it.status == MapPinStatus.QUEUED }
        val failedCount = pins.count { it.status == MapPinStatus.FAILED }
        tv.tvMapLegendTesting.text = "\u25CF Testing: $testingCount"
        tv.tvMapLegendWorking.text = "\u25CF Working: $workingCount"
        tv.tvMapLegendQueued.text = "\u25CF Queued: $queuedCount"
        tv.tvMapLegendFailed.text = "\u25CF Failed: $failedCount"

        renderTvCombinedLocationsCard(snap, displayResults)
    }

    private fun renderTvCombinedLocationsCard(
        snap: RunnerSnapshot,
        displayResults: List<LocationTestResult>
    ) {
        val tv = binding.tvDashboard

        val graphSummary = WorkingComparisonHelper.buildForGraph(
            results = displayResults,
            sortMode = comparisonSortMode
        )

        // Pair each working comparison row back to its full LocationTestResult for click-details
        val workingByKey = displayResults
            .filter { it.status == TestStatus.PASS }
            .associateBy { it.server?.id ?: it.location }
        val workingPairs = graphSummary?.rows?.mapNotNull { row ->
            val res = workingByKey[row.server?.id ?: row.location]
                ?: displayResults.firstOrNull {
                    it.status == TestStatus.PASS &&
                        (it.server?.displayName() == row.location || it.location == row.location)
                }
            res?.let { row to it }
        }.orEmpty()

        val otherItems: List<LocationTestResult> = displayResults
            .filter { it.status != TestStatus.PASS }
            .sortedBy {
                when (it.status) {
                    TestStatus.CONNECTING_VPN, TestStatus.TESTING_STREAM -> 0
                    TestStatus.PLAYLIST_ONLY_OK -> 1
                    TestStatus.FAIL -> 2
                    TestStatus.VPN_ERROR -> 3
                    TestStatus.PENDING -> 4
                    else -> 5
                }
            }

        tv.tvTvCombinedTitle.text = if (workingPairs.isNotEmpty()) {
            "Locations (${workingPairs.size} working)"
        } else if (snap.isRunning && displayResults.isNotEmpty()) {
            "Locations (${displayResults.size} in test)"
        } else {
            "Locations (${displayResults.size} ready)"
        }

        val maxLatencyMs = (workingPairs.maxOfOrNull { it.first.latencyMs } ?: 1L).coerceAtLeast(1L)
        val entries = buildList<TvLocationCardEntry>(workingPairs.size + otherItems.size + 1) {
            for ((row, result) in workingPairs) {
                val key = result.server?.id ?: result.location
                add(
                    TvLocationCardEntry.Working(
                        id = key,
                        pinId = key,
                        row = row,
                        result = result,
                        maxLatencyMs = maxLatencyMs
                    )
                )
            }
            if (workingPairs.isNotEmpty() && otherItems.isNotEmpty()) {
                add(TvLocationCardEntry.Divider)
            }
            for (item in otherItems) {
                val key = item.server?.id ?: item.location
                add(
                    TvLocationCardEntry.Pill(
                        id = key,
                        pinId = key,
                        result = item
                    )
                )
            }
        }

        tvLocationsAdapter?.submitList(entries) {
            tv.rvTvCombinedLocations.post { updateTvCombinedFooter() }
        }
    }

    private fun updateTvCombinedFooter() {
        if (!isTvMode) return
        val tv = binding.tvDashboard
        val list = tvLocationsAdapter?.currentList.orEmpty()
        val dividerIdx = list.indexOfFirst { it is TvLocationCardEntry.Divider }
        val locationTotal = if (dividerIdx >= 0) list.size - 1 else list.size
        if (locationTotal <= 0) {
            tv.tvTvCombinedOverflow.text = TvCombinedCardLayoutPlanner.formatNavigationStatus(0, 0, 0)
            return
        }
        val lm = tvLocationsLayoutManager
        val firstRaw = lm?.findFirstVisibleItemPosition() ?: RecyclerView.NO_POSITION
        val lastRaw = lm?.findLastVisibleItemPosition() ?: RecyclerView.NO_POSITION
        val safeFirstRaw = if (firstRaw == RecyclerView.NO_POSITION) 0 else firstRaw
        val safeLastRaw = if (lastRaw == RecyclerView.NO_POSITION) (list.size - 1) else lastRaw

        val firstLoc = if (dividerIdx in 0 until safeFirstRaw) safeFirstRaw - 1 else safeFirstRaw
        val lastLoc = if (dividerIdx in 0..safeLastRaw) (safeLastRaw - 1).coerceAtLeast(0) else safeLastRaw
        tv.tvTvCombinedOverflow.text = TvCombinedCardLayoutPlanner.formatNavigationStatus(
            firstVisibleIndex = firstLoc.coerceIn(0, locationTotal - 1),
            lastVisibleIndex = lastLoc.coerceIn(0, locationTotal - 1),
            totalCount = locationTotal
        )
    }

    private fun showLocationDetailsDialog(item: LocationTestResult) {
        val flagAndCity = GeoLocationLookup.formatFlagAndCity(item.server, item.location)
        val statusLabel = when (item.status) {
            TestStatus.PASS -> "WORKING"
            TestStatus.CONNECTING_VPN -> "CONNECTING VPN"
            TestStatus.TESTING_STREAM -> "CURRENTLY TESTING"
            TestStatus.PENDING -> "QUEUED"
            TestStatus.PLAYLIST_ONLY_OK -> "STREAM ERROR (Playlist OK)"
            TestStatus.FAIL -> "BLOCKED / FAILED"
            TestStatus.VPN_ERROR -> "VPN ERROR"
            TestStatus.SKIPPED -> "SKIPPED"
        }

        val details = buildString {
            appendLine("Status: $statusLabel")
            item.server?.let { srv ->
                appendLine("Location: ${srv.displayName()} (${srv.vendor.displayName})")
                val loadText = if (srv.vendor == VpnVendor.CUSTOM && srv.load <= 0) "" else " • Load ${srv.load}%"
                appendLine("Server: ${srv.endpointHost}$loadText")
            }
            appendLine("Exit IP: ${item.exitIp?.shortLabel() ?: "Not checked yet"}")
            val c = item.check
            if (c != null) {
                appendLine()
                if (c.streamOk) {
                    val speedStr = if (c.streamSpeedKbps >= 1000) {
                        String.format(Locale.US, "%.1f Mbps (%d kbps)", c.streamSpeedKbps / 1000.0, c.streamSpeedKbps)
                    } else {
                        "${c.streamSpeedKbps} kbps"
                    }
                    val tier = WorkingComparisonHelper.classifyQualityTier(c.streamSpeedKbps)
                    appendLine("Latency (TTFB): ${c.streamTtfbMs} ms")
                    appendLine("Download Speed: $speedStr")
                    if (tier.badge.isNotBlank()) {
                        appendLine("Quality Readiness: ${tier.label} (${tier.badge})")
                    }
                    appendLine("Format: ${c.streamFormatDetected ?: "Stream"} (${c.streamBytesRead / 1024} KB sampled)")
                    c.testedChannelName?.takeIf { it.isNotBlank() }?.let { appendLine("Channel: $it") }
                    c.usedUserAgent?.takeIf { it.isNotBlank() }?.let { appendLine("User-Agent: $it") }
                } else {
                    appendLine("Playlist: ${if (c.playlistOk) "OK (${c.channelsFound} ch)" else "FAIL — ${c.playlistError ?: "Error"}"}")
                    if (c.playlistOk) {
                        appendLine("Stream Error: ${c.streamError ?: "Failed"}")
                    }
                }
            } else {
                item.note?.takeIf { it.isNotBlank() }?.let {
                    appendLine()
                    appendLine("Info: $it")
                }
            }
        }.trimEnd()

        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_location_details, null)
        val tvBody = dialogView.findViewById<TextView>(R.id.tvLocationDetailsBody)
        val btnTrace = dialogView.findViewById<MaterialButton>(R.id.btnLocDialogTrace)
        val btnClose = dialogView.findViewById<MaterialButton>(R.id.btnLocDialogClose)
        val btnConnect = dialogView.findViewById<MaterialButton>(R.id.btnLocDialogConnect)

        tvBody.text = details
        if (isTvMode) {
            btnTrace.text = "HTTP Trace"
            btnConnect.text = "Connect VPN Here"
        }

        val server = item.server
        val trace = item.check?.diagnosticTrace
        btnConnect.visibility = if (server != null) View.VISIBLE else View.GONE
        btnTrace.visibility = if (!trace.isNullOrBlank()) View.VISIBLE else View.GONE

        val dialog = themedDialog(flagAndCity, null)
            .setView(dialogView)
            .create()

        btnClose.setOnClickListener {
            dialog.dismiss()
        }
        if (server != null) {
            btnConnect.setOnClickListener {
                dialog.dismiss()
                connectToVpnServer(server)
            }
        }
        if (!trace.isNullOrBlank()) {
            btnTrace.setOnClickListener {
                dialog.dismiss()
                themedDialog("HTTP Trace — $flagAndCity", R.drawable.ic_logs)
                    .setMessage(trace)
                    .setNeutralButton("Close", null)
                    .setPositiveButton("Copy") { _, _ -> copyToClipboard("HTTP Trace", trace) }
                    .create()
                    .showWithTvFocus(AlertDialog.BUTTON_NEUTRAL)
            }
        }

        if (isTvMode) {
            val teal = ContextCompat.getColor(this, R.color.surfshark_teal)
            val darkBg = ContextCompat.getColor(this, R.color.surface_dark)
            val onPrimary = Color.parseColor("#041F20")
            val primaryText = ContextCompat.getColor(this, R.color.text_primary)
            val divider = ContextCompat.getColor(this, R.color.divider)

            TvFocusStyler.styleActionButton(btnConnect, isPrimaryFilled = true, teal, teal, onPrimary)
            TvFocusStyler.styleActionButton(btnTrace, isPrimaryFilled = false, teal, darkBg, teal)
            TvFocusStyler.styleActionButton(btnClose, isPrimaryFilled = false, divider, darkBg, primaryText)

            val visibleButtons = listOf(btnClose, btnTrace, btnConnect).filter { it.visibility == View.VISIBLE }
            for (i in visibleButtons.indices) {
                val cur = visibleButtons[i]
                cur.nextFocusLeftId = visibleButtons.getOrNull(i - 1)?.id ?: cur.id
                cur.nextFocusRightId = visibleButtons.getOrNull(i + 1)?.id ?: cur.id
                cur.nextFocusUpId = cur.id
                cur.nextFocusDownId = cur.id
            }

            dialog.setOnShowListener {
                val primaryTarget = if (server != null) btnConnect else btnClose
                primaryTarget.post { primaryTarget.requestFocus() }
            }
        }

        dialog.show()
    }

    private fun renderWorkingComparison(snap: RunnerSnapshot) {
        val summary = WorkingComparisonHelper.build(
            results = snap.results,
            stopOnFirstWorking = snap.stopOnFirstWorking,
            sortMode = comparisonSortMode
        )
        if (summary == null) {
            binding.cardWorkingComparison.visibility = View.GONE
            return
        }

        binding.cardWorkingComparison.visibility = View.VISIBLE
        binding.tvComparisonTitle.text = "Latency, Speed & Load (${summary.rows.size} working)"
        binding.tvComparisonHighlights.text = buildString {
            val bestTier = summary.bestOverall.qualityTier.badge.takeIf { it.isNotBlank() }?.let { " • $it" } ?: ""
            append("\u2605 Best overall: ${GeoLocationLookup.formatFlagAndCity(summary.bestOverall.server, summary.bestOverall.location)} (${summary.bestOverall.overallScorePercent}/100$bestTier)")
            append("\n\u26A1 Lowest latency: ${GeoLocationLookup.formatFlagAndCity(summary.lowestLatency.server, summary.lowestLatency.location)} (${summary.lowestLatency.latencyMs}ms)")
            append("\n\uD83D\uDE80 Highest speed: ${GeoLocationLookup.formatFlagAndCity(summary.highestSpeed.server, summary.highestSpeed.location)} (${summary.highestSpeed.speedKbps} kbps)")
            summary.lowestLoad?.let { bestLoad ->
                append("\n\uD83D\uDCCA Lowest load: ${GeoLocationLookup.formatFlagAndCity(bestLoad.server, bestLoad.location)} (${bestLoad.serverLoadPercent}%)")
            }
            append(" • Tap any row for IP & Connect")
        }
        binding.graphPhoneWorking.setData(summary.rows, maxRows = 6)

        val maxCollapsedRows = 6
        val visibleRows = if (showAllComparisonRows || summary.rows.size <= maxCollapsedRows) {
            summary.rows
        } else {
            summary.rows.take(maxCollapsedRows)
        }

        val workingByKey = snap.results
            .filter { it.status == TestStatus.PASS }
            .associateBy { it.server?.id ?: it.location }

        val container = binding.llComparisonRows
        container.removeAllViews()
        val inflater = LayoutInflater.from(this)
        for (row in visibleRows) {
            val rowView = inflater.inflate(R.layout.item_working_comparison, container, false)
            rowView.findViewById<TextView>(R.id.tvCompRank).text = "#${row.rank}"
            val flag = GeoLocationLookup.resolveCountryFlag(row.server, row.location)
            rowView.findViewById<TextView>(R.id.tvCompLocation).text =
                if (flag.isNotBlank()) "$flag ${row.location}" else row.location
            QualityBadgeStyler.bind(rowView.findViewById(R.id.tvCompQualityBadge), row.qualityTier)

            val tvBadges = rowView.findViewById<TextView>(R.id.tvCompBadges)
            val badges = buildList {
                if (row.isBestOverall) add("\u2605 Best")
                if (row.isLowestLatency) add("\u26A1 Low ms")
                if (row.isHighestSpeed) add("\uD83D\uDE80 Fast")
                if (row.isLowestLoad) add("\uD83D\uDCCA Low load")
            }
            if (badges.isNotEmpty()) {
                tvBadges.text = badges.joinToString(" • ")
                tvBadges.visibility = View.VISIBLE
            } else {
                tvBadges.visibility = View.GONE
            }

            rowView.findViewById<TextView>(R.id.tvCompLatency).text = "Lat: ${row.latencyMs}ms"
            val barLatency = rowView.findViewById<LinearProgressIndicator>(R.id.barCompLatency)
            barLatency.progress = row.latencyScorePercent
            val latencyColorRes = when {
                row.latencyScorePercent >= 75 -> R.color.status_pass
                row.latencyScorePercent >= 45 -> R.color.status_warn
                else -> R.color.status_fail
            }
            barLatency.setIndicatorColor(ContextCompat.getColor(this, latencyColorRes))

            val speedCompact = if (row.speedKbps >= 1000) {
                String.format(Locale.US, "%.1fM", row.speedKbps / 1000.0)
            } else {
                "${row.speedKbps}k"
            }
            rowView.findViewById<TextView>(R.id.tvCompSpeed).text = "Spd: $speedCompact"
            rowView.findViewById<LinearProgressIndicator>(R.id.barCompSpeed).progress =
                row.speedPercentOfMax

            val loadPct = row.serverLoadPercent
            val tvLoad = rowView.findViewById<TextView>(R.id.tvCompLoad)
            val barLoad = rowView.findViewById<LinearProgressIndicator>(R.id.barCompLoad)
            if (loadPct != null) {
                tvLoad.text = "Load: $loadPct%"
                barLoad.progress = loadPct.coerceIn(5, 100)
                val loadColor = when {
                    loadPct <= 40 -> Color.parseColor("#A78BFA")
                    loadPct <= 75 -> Color.parseColor("#F59E0B")
                    else -> Color.parseColor("#F85149")
                }
                barLoad.setIndicatorColor(loadColor)
            } else {
                tvLoad.text = "Load: --"
                barLoad.progress = 0
            }

            val matchedResult = workingByKey[row.server?.id ?: row.location]
                ?: snap.results.firstOrNull {
                    it.status == TestStatus.PASS &&
                        (it.server?.displayName() == row.location || it.location == row.location)
                }
            if (matchedResult != null) {
                rowView.setOnClickListener { showLocationDetailsDialog(matchedResult) }
            } else if (row.server != null) {
                rowView.setOnClickListener { connectToVpnServer(row.server) }
            }
            container.addView(rowView)
        }

        if (summary.rows.size > maxCollapsedRows) {
            binding.btnComparisonToggleAll.visibility = View.VISIBLE
            binding.btnComparisonToggleAll.text = if (showAllComparisonRows) {
                "Show top $maxCollapsedRows"
            } else {
                "Show all ${summary.rows.size} working locations"
            }
        } else {
            binding.btnComparisonToggleAll.visibility = View.GONE
        }
    }

    private fun startWireGuardAutoTest() {
        val config = buildConfigOrWarn(requireVpnCredentials = true) ?: return
        if (!config.testAllLocations && config.selectedServerIds.isEmpty()) {
            toast("Please select at least one location.")
            return
        }
        val selectedPreview = getSelectedServers()
        ensureVpnPermissionThen {
            TestRunnerRepository.markStarting(
                message = "Starting — loading ${currentVendor.displayName} VPN locations...",
                initialServers = selectedPreview
            )
            ContextCompat.startForegroundService(
                this,
                TestRunnerForegroundService.startWireGuardBatchIntent(this, config)
            )
        }
    }

    private fun ensureVpnPermissionThen(onGranted: () -> Unit) {
        val prepIntent = WireGuardVpnManager.prepareVpnIntent(this)
        if (prepIntent == null) {
            onGranted()
        } else {
            pendingVpnAction = onGranted
            try {
                requestVpnPermission.launch(prepIntent)
            } catch (_: ActivityNotFoundException) {
                pendingVpnAction = null
                toast("This TV/device does not expose the Android VPN permission dialog.")
            }
        }
    }

    private fun buildConfigOrWarn(requireVpnCredentials: Boolean): TestConfig? {
        savePrefsFromInputs()
        val url = prefs.m3uUrl
        if (url.isBlank() || (!url.startsWith("http://", true) && !url.startsWith("https://", true))) {
            toast("Please enter a valid http:// or https:// M3U or stream URL.")
            return null
        }

        var key = prefs.getPrivateKey(currentVendor)
        val addr = prefs.getInterfaceAddress(currentVendor).ifBlank { currentVendor.defaultAddress }
        val dns = prefs.getInterfaceDns(currentVendor).ifBlank { currentVendor.defaultDns }

        if (requireVpnCredentials) {
            if (currentVendor == VpnVendor.CUSTOM) {
                if (availableServers.isEmpty()) {
                    themedDialog("Import WireGuard Configs", R.drawable.ic_help)
                        .setMessage("Import one or more .conf files or a .zip bundle from your VPN provider (Proton VPN, Windscribe, AirVPN, etc.).")
                        .setNeutralButton("Cancel", null)
                        .setNegativeButton("Setup Guide") { _, _ -> showVendorSetupGuideDialog(VpnVendor.CUSTOM) }
                        .setPositiveButton("Import .conf / .zip") { _, _ -> launchWireGuardFilePicker() }
                        .create()
                        .showWithTvFocus(AlertDialog.BUTTON_POSITIVE)
                    return null
                }
            } else {
                if (!WireGuardConfParser.isRawPrivateKey(key)) {
                    themedDialog("${currentVendor.displayName} Key Needed", R.drawable.ic_help)
                        .setMessage(
                            "Paste your ${currentVendor.displayName} WireGuard Private Key or tap 'Import .conf'.\n\n" +
                                "Tap 'Setup Guide' for step-by-step instructions."
                        )
                        .setNeutralButton("Cancel", null)
                        .setPositiveButton("Setup Guide") { _, _ -> showVendorSetupGuideDialog(currentVendor) }
                        .create()
                        .showWithTvFocus(AlertDialog.BUTTON_POSITIVE)
                    return null
                }
                if (currentVendor.requiresAccountAddress && addr.isBlank()) {
                    themedDialog("${currentVendor.displayName} Account IP Needed", R.drawable.ic_help)
                        .setMessage(
                            "${currentVendor.displayName} assigns a unique IP address per WireGuard key. " +
                                "Import any single .conf file from ${currentVendor.displayName} to auto-fill both your key and IP."
                        )
                        .setNeutralButton("Cancel", null)
                        .setNegativeButton("Setup Guide") { _, _ -> showVendorSetupGuideDialog(currentVendor) }
                        .setPositiveButton("Import .conf") { _, _ -> launchWireGuardFilePicker() }
                        .create()
                        .showWithTvFocus(AlertDialog.BUTTON_POSITIVE)
                    return null
                }
            }
        } else {
            key = key.trim()
        }

        val testAll = prefs.isSelectAllLocations(currentVendor)
        val selectedIds = if (testAll) emptyList() else prefs.getSelectedServerIds(currentVendor).toList()

        return TestConfig(
            vendor = currentVendor,
            m3uUrl = url,
            selectedServerIds = selectedIds,
            testAllLocations = testAll,
            wireGuardPrivateKey = key,
            interfaceAddress = addr,
            interfaceDns = dns,
            userAgent = prefs.userAgent,
            channelFilter = prefs.channelFilter,
            stopOnFirstWorking = prefs.stopOnFirstWorking,
            smartTestOrder = prefs.smartTestOrder,
            streamReadTargetBytes = prefs.streamSampleBytes
        )
    }

    private fun copyResultsReport() {
        val snap = TestRunnerRepository.snapshot.value
        val results = snap.results
        if (results.isEmpty()) {
            toast("No test results yet.")
            return
        }
        val sb = StringBuilder()
        sb.appendLine("VPN Stream Checker Report (${currentVendor.displayName})")
        sb.appendLine("============================================")
        val comparison = WorkingComparisonHelper.build(
            results = results,
            stopOnFirstWorking = snap.stopOnFirstWorking,
            sortMode = comparisonSortMode
        )
        if (comparison != null) {
            sb.appendLine(WorkingComparisonHelper.formatTextReport(comparison))
        }
        for (r in results) {
            val name = r.server?.displayName() ?: r.location
            sb.append("$name: ${r.status}")
            r.exitIp?.let { sb.append(" | IP=${it.shortLabel()}") }
            r.check?.let { c ->
                if (c.overallPass) {
                    sb.append(" | ${c.streamFormatDetected} ${c.streamTtfbMs}ms ${c.streamSpeedKbps}kbps UA=${c.usedUserAgent}")
                } else {
                    sb.append(" | Error=${c.streamError ?: c.playlistError}")
                }
            } ?: r.note?.let { sb.append(" | $it") }
            sb.appendLine()
        }
        copyToClipboard("VPN Stream Report", sb.toString())
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        toast("Copied $label to clipboard")
    }

    private fun openTipJarDialog() {
        val inflater = LayoutInflater.from(this)
        val dialogView = inflater.inflate(R.layout.dialog_tip_jar, null)
        val tvHandle = dialogView.findViewById<TextView>(R.id.tvTipPayPalHandle)
        val container = dialogView.findViewById<LinearLayout>(R.id.llTipOptionsContainer)

        tvHandle.text = "paypal.me/${TipCatalog.PAYPAL_HANDLE}"

        var dialog: AlertDialog? = null
        for (option in TipCatalog.options) {
            val card = inflater.inflate(R.layout.item_tip_option, container, false)
            card.findViewById<TextView>(R.id.tvTipOptionEmoji).text = option.emoji
            card.findViewById<TextView>(R.id.tvTipOptionTitle).text = option.title
            card.findViewById<TextView>(R.id.tvTipOptionSubtitle).text = option.subtitle
            card.findViewById<TextView>(R.id.tvTipOptionAmount).text = option.amountLabel
            card.setOnClickListener {
                dialog?.dismiss()
                openExternalUrl(option.url)
            }
            container.addView(card)
        }

        dialog = themedDialog("Buy Me a Tea", R.drawable.ic_coffee)
            .setView(dialogView)
            .setNeutralButton("Close", null)
            .setPositiveButton("Copy Link") { _, _ ->
                copyToClipboard("PayPal.Me Link", TipCatalog.PAYPAL_BASE_URL)
            }
            .create()

        dialog.show()
    }

    private fun isTelevisionDevice(): Boolean {
        val uiMode = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        if (uiMode?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return true
        return packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }

    private fun friendlyDeviceName(): String {
        val prefix = if (isTelevisionDevice()) "\uD83D\uDCFA " else "\uD83D\uDCF1 "
        val model = Build.MODEL?.trim().orEmpty()
        val mfr = Build.MANUFACTURER?.trim().orEmpty()
        val label = when {
            model.isBlank() -> if (isTelevisionDevice()) "Google TV" else "Android Phone"
            mfr.isNotBlank() && !model.startsWith(mfr, ignoreCase = true) -> "$mfr $model"
            else -> model
        }
        return (prefix + label).take(36)
    }

    private fun openLanSyncDialog() {
        savePrefsFromInputs()
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_lan_sync, null)
        val toggleMode = dialogView.findViewById<MaterialButtonToggleGroup>(R.id.toggleSyncMode)
        val tvVpnWarning = dialogView.findViewById<TextView>(R.id.tvSyncVpnWarning)

        val panelReceive = dialogView.findViewById<LinearLayout>(R.id.panelSyncReceive)
        val tvReceivePin = dialogView.findViewById<TextView>(R.id.tvSyncReceivePin)
        val tvReceiveAddress = dialogView.findViewById<TextView>(R.id.tvSyncReceiveAddress)
        val progressReceive = dialogView.findViewById<LinearProgressIndicator>(R.id.progressSyncReceive)
        val tvReceiveStatus = dialogView.findViewById<TextView>(R.id.tvSyncReceiveStatus)

        val panelSend = dialogView.findViewById<LinearLayout>(R.id.panelSyncSend)
        val tvSendSummary = dialogView.findViewById<TextView>(R.id.tvSyncSendSummary)
        val tvPeersHeader = dialogView.findViewById<TextView>(R.id.tvSyncPeersHeader)
        val llDiscoveredPeers = dialogView.findViewById<LinearLayout>(R.id.llSyncDiscoveredPeers)
        val etTargetHost = dialogView.findViewById<TextInputEditText>(R.id.etSyncTargetHost)
        val etPin = dialogView.findViewById<TextInputEditText>(R.id.etSyncPin)
        val btnSendNow = dialogView.findViewById<MaterialButton>(R.id.btnSyncSendNow)
        val tvSendStatus = dialogView.findViewById<TextView>(R.id.tvSyncSendStatus)
        val tvLocalIpHint = dialogView.findViewById<TextView>(R.id.tvSyncLocalIpHint)

        if (WireGuardVpnManager.activeServer != null) {
            tvVpnWarning.visibility = View.VISIBLE
        }

        val localIp = LanSyncManager.getLocalIpv4Address()
        if (!localIp.isNullOrBlank()) {
            tvLocalIpHint.text = "Your Wi-Fi IP: $localIp • AES-256-GCM encrypted • Zero cloud servers"
        }

        val localDeviceName = friendlyDeviceName()
        val exportPreview = prefs.exportSyncPayload(localDeviceName)
        tvSendSummary.text = "Will send: ${exportPreview.summaryLine()}"

        var receiverSession: LanSyncReceiverSession? = null
        var discoverySession: Closeable? = null
        var selectedPeer: DiscoveredSyncPeer? = null
        var activeDialog: AlertDialog? = null

        fun stopAllSyncSessions() {
            receiverSession?.close()
            receiverSession = null
            discoverySession?.close()
            discoverySession = null
        }

        fun renderDiscoveredPeers(peers: List<DiscoveredSyncPeer>) {
            llDiscoveredPeers.removeAllViews()
            if (peers.isEmpty()) {
                tvPeersHeader.text = "Scanning Wi-Fi for devices in Receive mode..."
                return
            }
            tvPeersHeader.text = "Devices ready on Wi-Fi (${peers.size}) — tap to select:"
            for (peer in peers) {
                val btn = MaterialButton(
                    this,
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    text = "${peer.deviceName}  (${peer.addressLabel()})"
                    textSize = 12f
                    isAllCaps = false
                    setOnClickListener {
                        selectedPeer = peer
                        etTargetHost.setText(peer.addressLabel())
                        etPin.requestFocus()
                        toast("Selected ${peer.deviceName}. Enter the 4-digit PIN.")
                    }
                }
                llDiscoveredPeers.addView(btn)
            }
            // Auto-fill the first discovered device if the user hasn't typed an address yet
            if (etTargetHost.text.isNullOrBlank()) {
                val first = peers.first()
                selectedPeer = first
                etTargetHost.setText(first.addressLabel())
            }
        }

        fun activateReceiveMode() {
            stopAllSyncSessions()
            panelSend.visibility = View.GONE
            panelReceive.visibility = View.VISIBLE
            progressReceive.visibility = View.VISIBLE
            tvReceiveStatus.text = "Waiting on Wi-Fi for incoming config..."

            val session = LanSyncManager.startReceiver(
                scope = lifecycleScope,
                deviceName = localDeviceName,
                onReceived = { incoming ->
                    runOnUiThread {
                        prefs.applySyncPayload(incoming)
                        catalog.clearMemoryCache(VpnVendor.CUSTOM)
                        restorePrefs()
                        selectVendor(
                            vendor = incoming.selectedVendor,
                            savePrevious = false,
                            forceRefreshApi = false
                        )
                        activeDialog?.dismiss()
                        themedDialog("Sync Complete!", R.drawable.ic_sync)
                            .setMessage(
                                "Imported config from ${incoming.sourceDevice}:\n\n" +
                                    incoming.summaryLine()
                            )
                            .setPositiveButton("Awesome", null)
                            .show()
                    }
                },
                onStatusError = { errMsg ->
                    runOnUiThread {
                        progressReceive.visibility = View.GONE
                        tvReceiveStatus.text = errMsg
                    }
                }
            )
            receiverSession = session
            tvReceivePin.text = session.pin
            tvReceiveAddress.text = "Wi-Fi Address: ${session.addressDisplay()}"
        }

        fun activateSendMode() {
            stopAllSyncSessions()
            panelReceive.visibility = View.GONE
            panelSend.visibility = View.VISIBLE
            tvSendStatus.visibility = View.GONE
            renderDiscoveredPeers(emptyList())

            discoverySession = LanSyncManager.startDiscovery(
                scope = lifecycleScope,
                onPeersChanged = { peers ->
                    runOnUiThread {
                        renderDiscoveredPeers(peers)
                    }
                }
            )
        }

        btnSendNow.setOnClickListener {
            savePrefsFromInputs()
            val rawHost = etTargetHost.text?.toString().orEmpty()
            val endpoint = LanSyncManager.parseTargetAddress(rawHost, LanSyncManager.getLocalIpv4Address())
            if (endpoint == null) {
                tvSendStatus.text = "Select a discovered device or enter the IP:Port shown on the other screen."
                tvSendStatus.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val pin = etPin.text?.toString()?.trim().orEmpty()
            if (pin.length != 4 || !pin.all { it.isDigit() }) {
                tvSendStatus.text = "Enter the 4-digit PIN shown on the receiving screen."
                tvSendStatus.visibility = View.VISIBLE
                return@setOnClickListener
            }

            val knownSalt = selectedPeer
                ?.takeIf { it.ip == endpoint.host && it.port == endpoint.port }
                ?.saltBase64
            val payloadToSend = prefs.exportSyncPayload(localDeviceName)

            btnSendNow.isEnabled = false
            tvSendStatus.text = "Encrypting & sending to ${endpoint.host}:${endpoint.port}..."
            tvSendStatus.setTextColor(ContextCompat.getColor(this, R.color.surfshark_teal))
            tvSendStatus.visibility = View.VISIBLE

            lifecycleScope.launch {
                val res = LanSyncManager.sendToReceiver(
                    host = endpoint.host,
                    port = endpoint.port,
                    pin = pin,
                    payload = payloadToSend,
                    knownSaltBase64 = knownSalt
                )
                btnSendNow.isEnabled = true
                if (res.isSuccess) {
                    val msg = res.getOrDefault("Config synced!")
                    tvSendStatus.text = msg
                    tvSendStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.status_pass))
                    toast(msg)
                    activeDialog?.dismiss()
                } else {
                    tvSendStatus.text = res.exceptionOrNull()?.message ?: "Sync failed."
                    tvSendStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.status_fail))
                }
            }
        }

        val dialog = themedDialog("Sync Phone \u2194 TV", R.drawable.ic_sync)
            .setView(dialogView)
            .setNegativeButton("Close", null)
            .create()
        activeDialog = dialog

        var suppressModeEvent = false
        toggleMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || suppressModeEvent) return@addOnButtonCheckedListener
            when (checkedId) {
                R.id.btnSyncModeReceive -> activateReceiveMode()
                R.id.btnSyncModeSend -> activateSendMode()
            }
        }

        dialog.setOnShowListener {
            val defaultReceive = isTelevisionDevice()
            suppressModeEvent = true
            toggleMode.check(if (defaultReceive) R.id.btnSyncModeReceive else R.id.btnSyncModeSend)
            suppressModeEvent = false
            if (defaultReceive) activateReceiveMode() else activateSendMode()
        }

        dialog.setOnDismissListener {
            stopAllSyncSessions()
        }

        dialog.show()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                requestNotifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        internal var autoRefreshCatalogOnStart: Boolean = true
    }
}
