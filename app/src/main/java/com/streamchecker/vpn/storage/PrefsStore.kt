package com.streamchecker.vpn.storage

import android.content.Context
import com.streamchecker.vpn.model.TestConfig
import com.streamchecker.vpn.model.VpnVendor

class PrefsStore(context: Context) {

    private val prefs = context.getSharedPreferences("vpn_stream_checker_prefs", Context.MODE_PRIVATE)

    var selectedVendor: VpnVendor
        get() = VpnVendor.fromNameOrDefault(prefs.getString(KEY_VENDOR, VpnVendor.SURFSHARK.name))
        set(value) = prefs.edit().putString(KEY_VENDOR, value.name).apply()

    fun getPrivateKey(vendor: VpnVendor): String =
        prefs.getString("wg_key_${vendor.name}", "").orEmpty()

    fun setPrivateKey(vendor: VpnVendor, value: String) {
        prefs.edit().putString("wg_key_${vendor.name}", value.trim()).apply()
    }

    fun getInterfaceAddress(vendor: VpnVendor): String =
        prefs.getString("wg_addr_${vendor.name}", vendor.defaultAddress).orEmpty()

    fun setInterfaceAddress(vendor: VpnVendor, value: String) {
        prefs.edit().putString("wg_addr_${vendor.name}", value.trim()).apply()
    }

    fun getInterfaceDns(vendor: VpnVendor): String =
        prefs.getString("wg_dns_${vendor.name}", vendor.defaultDns).orEmpty()

    fun setInterfaceDns(vendor: VpnVendor, value: String) {
        prefs.edit().putString("wg_dns_${vendor.name}", value.trim()).apply()
    }

    fun isSelectAllLocations(vendor: VpnVendor): Boolean =
        prefs.getBoolean("select_all_${vendor.name}", true)

    fun setSelectAllLocations(vendor: VpnVendor, value: Boolean) {
        prefs.edit().putBoolean("select_all_${vendor.name}", value).apply()
    }

    fun getSelectedServerIds(vendor: VpnVendor): Set<String> =
        prefs.getStringSet("selected_ids_${vendor.name}", emptySet())?.toSet() ?: emptySet()

    fun setSelectedServerIds(vendor: VpnVendor, ids: Set<String>) {
        prefs.edit().putStringSet("selected_ids_${vendor.name}", ids.toSet()).apply()
    }

    fun getLastWorkedServerIds(vendor: VpnVendor): Set<String> =
        prefs.getStringSet("last_worked_ids_${vendor.name}", emptySet())?.toSet() ?: emptySet()

    fun setLastWorkedServerIds(
        vendor: VpnVendor,
        ids: Set<String>,
        testedAtMs: Long = System.currentTimeMillis()
    ) {
        prefs.edit()
            .putStringSet("last_worked_ids_${vendor.name}", ids.toSet())
            .putLong("last_worked_ts_${vendor.name}", testedAtMs)
            .apply()
    }

    fun getLastWorkedAtMs(vendor: VpnVendor): Long =
        prefs.getLong("last_worked_ts_${vendor.name}", 0L)

    fun getCachedCatalogJson(vendor: VpnVendor): String =
        prefs.getString("catalog_json_${vendor.name}", "").orEmpty()

    fun setCachedCatalogJson(vendor: VpnVendor, json: String, updatedAtMs: Long = System.currentTimeMillis()) {
        prefs.edit()
            .putString("catalog_json_${vendor.name}", json)
            .putLong("catalog_ts_${vendor.name}", updatedAtMs)
            .apply()
    }

    fun getCatalogUpdatedAtMs(vendor: VpnVendor): Long =
        prefs.getLong("catalog_ts_${vendor.name}", 0L)

    var m3uUrl: String
        get() = prefs.getString(KEY_M3U_URL, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_M3U_URL, value.trim()).apply()

    var channelFilter: String
        get() = prefs.getString(KEY_CHANNEL_FILTER, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_CHANNEL_FILTER, value.trim()).apply()

    var userAgent: String
        get() = prefs.getString(KEY_USER_AGENT, TestConfig.AUTO_USER_AGENT)
            ?: TestConfig.AUTO_USER_AGENT
        set(value) = prefs.edit().putString(
            KEY_USER_AGENT,
            value.trim().ifEmpty { TestConfig.AUTO_USER_AGENT }
        ).apply()

    /** Default is false so tests run across all selected locations. */
    var stopOnFirstWorking: Boolean
        get() = prefs.getBoolean(KEY_STOP_ON_FIRST, false)
        set(value) = prefs.edit().putBoolean(KEY_STOP_ON_FIRST, value).apply()

    /** Target bytes to download per channel probe for speed measurement (96 KB .. 2 MB). */
    var streamSampleBytes: Int
        get() = prefs.getInt(KEY_STREAM_SAMPLE_BYTES, TestConfig.DEFAULT_STREAM_SAMPLE_BYTES)
            .coerceIn(16_384, TestConfig.SAMPLE_2_MB)
        set(value) = prefs.edit()
            .putInt(KEY_STREAM_SAMPLE_BYTES, value.coerceIn(16_384, TestConfig.SAMPLE_2_MB))
            .apply()

    /** Optional local count of coffees sent via Google Play Billing (purely for thank-you message). */
    var tipsSentCount: Int
        get() = prefs.getInt(KEY_TIPS_SENT_COUNT, 0)
        set(value) = prefs.edit().putInt(KEY_TIPS_SENT_COUNT, value.coerceAtLeast(0)).apply()

    fun exportSyncPayload(sourceDevice: String): com.streamchecker.vpn.sync.SyncPayload {
        val vendorMap = VpnVendor.entries.associateWith { vendor ->
            com.streamchecker.vpn.sync.SyncVendorConfig(
                privateKey = getPrivateKey(vendor),
                interfaceAddress = getInterfaceAddress(vendor),
                interfaceDns = getInterfaceDns(vendor),
                selectAllLocations = isSelectAllLocations(vendor),
                selectedServerIds = getSelectedServerIds(vendor).sorted(),
                lastWorkedServerIds = getLastWorkedServerIds(vendor).sorted()
            )
        }
        return com.streamchecker.vpn.sync.SyncPayload(
            sourceDevice = sourceDevice,
            selectedVendor = selectedVendor,
            vendors = vendorMap,
            customServersJson = getCachedCatalogJson(VpnVendor.CUSTOM),
            m3uUrl = m3uUrl,
            userAgent = userAgent,
            channelFilter = channelFilter,
            stopOnFirstWorking = stopOnFirstWorking,
            streamSampleBytes = streamSampleBytes
        )
    }

    fun applySyncPayload(payload: com.streamchecker.vpn.sync.SyncPayload) {
        selectedVendor = payload.selectedVendor
        for ((vendor, cfg) in payload.vendors) {
            setPrivateKey(vendor, cfg.privateKey)
            setInterfaceAddress(vendor, cfg.interfaceAddress.ifBlank { vendor.defaultAddress })
            setInterfaceDns(vendor, cfg.interfaceDns.ifBlank { vendor.defaultDns })
            setSelectAllLocations(vendor, cfg.selectAllLocations)
            setSelectedServerIds(vendor, cfg.selectedServerIds.toSet())
            if (cfg.lastWorkedServerIds.isNotEmpty() || getLastWorkedServerIds(vendor).isEmpty()) {
                setLastWorkedServerIds(vendor, cfg.lastWorkedServerIds.toSet())
            }
        }
        if (payload.customServersJson.isNotBlank()) {
            setCachedCatalogJson(VpnVendor.CUSTOM, payload.customServersJson)
        }
        m3uUrl = payload.m3uUrl
        userAgent = payload.userAgent
        channelFilter = payload.channelFilter
        stopOnFirstWorking = payload.stopOnFirstWorking
        streamSampleBytes = payload.streamSampleBytes
    }

    companion object {
        private const val KEY_VENDOR = "selected_vendor"
        private const val KEY_M3U_URL = "m3u_url"
        private const val KEY_CHANNEL_FILTER = "channel_filter"
        private const val KEY_USER_AGENT = "user_agent"
        private const val KEY_STOP_ON_FIRST = "stop_on_first_v4"
        private const val KEY_STREAM_SAMPLE_BYTES = "stream_sample_bytes"
        private const val KEY_TIPS_SENT_COUNT = "tips_sent_count"
    }
}
