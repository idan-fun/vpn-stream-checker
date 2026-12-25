package com.streamchecker.vpn.model

enum class VpnVendor(
    val displayName: String,
    val defaultAddress: String,
    val defaultDns: String,
    val defaultPort: Int,
    val requiresAccountAddress: Boolean,
    val hasLiveApi: Boolean,
    val setupUrl: String
) {
    SURFSHARK(
        displayName = "Surfshark",
        defaultAddress = "10.14.0.2/16",
        defaultDns = "162.252.172.57, 149.154.159.92",
        defaultPort = 51820,
        requiresAccountAddress = false,
        hasLiveApi = true,
        setupUrl = "https://my.surfshark.com/vpn/manual-setup/main/wireguard"
    ),
    NORDVPN(
        displayName = "NordVPN (NordLynx)",
        defaultAddress = "10.5.0.2/32",
        defaultDns = "103.86.96.100, 103.86.99.100",
        defaultPort = 51820,
        requiresAccountAddress = false,
        hasLiveApi = true,
        setupUrl = "https://my.nordaccount.com/dashboard/nordvpn/manual-configuration/"
    ),
    MULLVAD(
        displayName = "Mullvad",
        defaultAddress = "",
        defaultDns = "10.64.0.1",
        defaultPort = 51820,
        requiresAccountAddress = true,
        hasLiveApi = true,
        setupUrl = "https://mullvad.net/en/account/wireguard-config"
    ),
    IVPN(
        displayName = "IVPN",
        defaultAddress = "",
        defaultDns = "172.16.0.1",
        defaultPort = 2049,
        requiresAccountAddress = true,
        hasLiveApi = true,
        setupUrl = "https://www.ivpn.net/account/wireguard-config"
    ),
    CUSTOM(
        displayName = "Custom (.conf / .zip)",
        defaultAddress = "",
        defaultDns = "1.1.1.1",
        defaultPort = 51820,
        requiresAccountAddress = false,
        hasLiveApi = false,
        setupUrl = "https://account.protonvpn.com/downloads"
    );

    companion object {
        fun fromNameOrDefault(name: String?): VpnVendor {
            if (name.isNullOrBlank()) return SURFSHARK
            return entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: SURFSHARK
        }
    }
}

enum class TestStatus {
    PENDING,
    CONNECTING_VPN,
    TESTING_STREAM,
    PASS,
    PLAYLIST_ONLY_OK,
    FAIL,
    VPN_ERROR,
    SKIPPED
}

data class VpnServer(
    val vendor: VpnVendor,
    val id: String,
    val country: String,
    val countryCode: String,
    val city: String,
    val region: String = "",
    val endpointHost: String,
    val endpointPort: Int = 51820,
    val pubKey: String,
    val load: Int = 0,
    // Optional per-config overrides used for imported .conf / .zip profiles (Proton, Windscribe, AirVPN, etc.)
    val privateKeyOverride: String? = null,
    val addressOverride: String? = null,
    val dnsOverride: String? = null,
    val presharedKey: String? = null,
    val mtu: Int = 1280,
    val latitude: Double? = null,
    val longitude: Double? = null
) {
    fun displayName(): String = when {
        city.isNotBlank() && !city.equals(country, ignoreCase = true) -> "$country — $city"
        country.isNotBlank() -> country
        else -> endpointHost
    }
}

data class ParsedWireGuardConf(
    val label: String,
    val privateKey: String?,
    val address: String?,
    val dns: String?,
    val mtu: Int?,
    val publicKey: String?,
    val presharedKey: String?,
    val endpointHost: String?,
    val endpointPort: Int?,
    val detectedVendor: VpnVendor
)

data class PlaylistEntry(
    val title: String,
    val group: String?,
    val url: String
)

data class ExitIpInfo(
    val ip: String,
    val country: String? = null,
    val city: String? = null,
    val org: String? = null
) {
    fun shortLabel(): String = buildString {
        append(ip)
        if (!country.isNullOrBlank()) {
            append(" (")
            if (!city.isNullOrBlank()) {
                append(city).append(", ")
            }
            append(country)
            append(")")
        }
    }
}

data class XtreamAccountInfo(
    val status: String?,
    val activeCons: Int?,
    val maxConnections: Int?,
    val expDate: String?
)

data class StreamCheckResult(
    val playlistOk: Boolean,
    val playlistHttpCode: Int?,
    val playlistLatencyMs: Long,
    val channelsFound: Int,
    val playlistError: String?,
    val streamOk: Boolean,
    val testedChannelName: String?,
    val streamHttpCode: Int?,
    val streamContentType: String?,
    val streamTtfbMs: Long,
    val streamBytesRead: Int,
    val streamSpeedKbps: Int,
    val streamFormatDetected: String?,
    val streamError: String?,
    val usedUserAgent: String? = null,
    val xtreamInfo: XtreamAccountInfo? = null,
    val diagnosticTrace: String? = null
) {
    val overallPass: Boolean
        get() = playlistOk && streamOk
}

data class LocationTestResult(
    val location: String,
    val server: VpnServer? = null,
    val status: TestStatus = TestStatus.PENDING,
    val exitIp: ExitIpInfo? = null,
    val check: StreamCheckResult? = null,
    val note: String? = null,
    val timestampMs: Long = System.currentTimeMillis()
)

data class TestConfig(
    val vendor: VpnVendor = VpnVendor.SURFSHARK,
    val m3uUrl: String,
    val selectedServerIds: List<String> = emptyList(),
    val testAllLocations: Boolean = true,
    val wireGuardPrivateKey: String = "",
    val interfaceAddress: String = "",
    val interfaceDns: String = "",
    val userAgent: String = AUTO_USER_AGENT,
    val channelFilter: String = "",
    val stopOnFirstWorking: Boolean = false,
    val smartTestOrder: Boolean = true,
    val postConnectDelaySec: Int = 0,
    val maxSampleChannels: Int = 3,
    val streamReadTargetBytes: Int = DEFAULT_STREAM_SAMPLE_BYTES,
    val cooldownBetweenLocationsSec: Int = 0
) {
    companion object {
        const val AUTO_USER_AGENT = "AUTO"
        const val DEFAULT_USER_AGENT = "TiviMate/4.7.0 (Android)"
        const val SAMPLE_96_KB = 98_304
        const val SAMPLE_512_KB = 524_288
        const val SAMPLE_1_MB = 1_048_576
        const val SAMPLE_2_MB = 2_097_152
        const val DEFAULT_STREAM_SAMPLE_BYTES = SAMPLE_96_KB

        fun formatSampleSizeLabel(bytes: Int): String = when {
            bytes >= SAMPLE_2_MB -> "2 MB"
            bytes >= SAMPLE_1_MB -> "1 MB"
            bytes >= SAMPLE_512_KB -> "512 KB"
            else -> "${(bytes / 1024).coerceAtLeast(16)} KB"
        }

        fun maxReadDurationMsForSample(bytes: Int): Long = when {
            bytes >= SAMPLE_2_MB -> 22_000L
            bytes >= SAMPLE_1_MB -> 15_000L
            bytes >= SAMPLE_512_KB -> 10_000L
            else -> 5_000L
        }
    }
}

data class RunnerSnapshot(
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val stopOnFirstWorking: Boolean = false,
    val connectedWireGuardServer: String? = null,
    val currentLocation: String? = null,
    val currentIndex: Int = 0,
    val totalLocations: Int = 0,
    val etaRemainingMs: Long? = null,
    val statusMessage: String = "Ready",
    val results: List<LocationTestResult> = emptyList(),
    val workingLocationFound: String? = null
)
