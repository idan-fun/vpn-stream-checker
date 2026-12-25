package com.streamchecker.vpn.sync

import com.streamchecker.vpn.model.TestConfig
import com.streamchecker.vpn.model.VpnVendor
import org.json.JSONArray
import org.json.JSONObject

data class SyncVendorConfig(
    val privateKey: String = "",
    val interfaceAddress: String = "",
    val interfaceDns: String = "",
    val selectAllLocations: Boolean = true,
    val selectedServerIds: List<String> = emptyList(),
    val lastWorkedServerIds: List<String> = emptyList()
)

data class SyncPayload(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val sourceDevice: String = "Android Device",
    val selectedVendor: VpnVendor = VpnVendor.SURFSHARK,
    val vendors: Map<VpnVendor, SyncVendorConfig> = emptyMap(),
    val customServersJson: String = "",
    val m3uUrl: String = "",
    val userAgent: String = TestConfig.AUTO_USER_AGENT,
    val channelFilter: String = "",
    val stopOnFirstWorking: Boolean = false,
    val streamSampleBytes: Int = TestConfig.DEFAULT_STREAM_SAMPLE_BYTES
) {
    fun summaryLine(): String {
        val parts = mutableListOf<String>()
        parts.add(selectedVendor.displayName)
        val activeVendorCfg = vendors[selectedVendor]
        if (selectedVendor == VpnVendor.CUSTOM) {
            if (customServersJson.isNotBlank()) parts.add("Custom .conf")
        } else if (!activeVendorCfg?.privateKey.isNullOrBlank()) {
            parts.add("Key ✓")
        }
        if (m3uUrl.isNotBlank()) parts.add("Stream URL ✓")
        val workedCount = activeVendorCfg?.lastWorkedServerIds?.size ?: 0
        if (workedCount > 0) parts.add("$workedCount last-worked")
        return parts.joinToString(" • ")
    }

    fun toJson(): String {
        val root = JSONObject()
        root.put("schemaVersion", schemaVersion)
        root.put("exportedAtMs", exportedAtMs)
        root.put("sourceDevice", sourceDevice)
        root.put("selectedVendor", selectedVendor.name)
        root.put("customServersJson", customServersJson)
        root.put("m3uUrl", m3uUrl)
        root.put("userAgent", userAgent)
        root.put("channelFilter", channelFilter)
        root.put("stopOnFirstWorking", stopOnFirstWorking)
        root.put("streamSampleBytes", streamSampleBytes)

        val vendorsObj = JSONObject()
        for ((vendor, cfg) in vendors) {
            val vo = JSONObject()
            vo.put("privateKey", cfg.privateKey)
            vo.put("interfaceAddress", cfg.interfaceAddress)
            vo.put("interfaceDns", cfg.interfaceDns)
            vo.put("selectAllLocations", cfg.selectAllLocations)
            vo.put("selectedServerIds", JSONArray(cfg.selectedServerIds))
            vo.put("lastWorkedServerIds", JSONArray(cfg.lastWorkedServerIds))
            vendorsObj.put(vendor.name, vo)
        }
        root.put("vendors", vendorsObj)
        return root.toString()
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1

        fun fromJson(raw: String): SyncPayload {
            val root = JSONObject(raw)
            val vendorsMap = mutableMapOf<VpnVendor, SyncVendorConfig>()
            val vendorsObj = root.optJSONObject("vendors")
            if (vendorsObj != null) {
                for (vendor in VpnVendor.entries) {
                    val vo = vendorsObj.optJSONObject(vendor.name) ?: continue
                    vendorsMap[vendor] = SyncVendorConfig(
                        privateKey = vo.optString("privateKey", ""),
                        interfaceAddress = vo.optString("interfaceAddress", vendor.defaultAddress),
                        interfaceDns = vo.optString("interfaceDns", vendor.defaultDns),
                        selectAllLocations = vo.optBoolean("selectAllLocations", true),
                        selectedServerIds = readStringList(vo.optJSONArray("selectedServerIds")),
                        lastWorkedServerIds = readStringList(vo.optJSONArray("lastWorkedServerIds"))
                    )
                }
            }
            return SyncPayload(
                schemaVersion = root.optInt("schemaVersion", CURRENT_SCHEMA_VERSION),
                exportedAtMs = root.optLong("exportedAtMs", System.currentTimeMillis()),
                sourceDevice = root.optString("sourceDevice", "Android Device"),
                selectedVendor = VpnVendor.fromNameOrDefault(root.optString("selectedVendor")),
                vendors = vendorsMap,
                customServersJson = root.optString("customServersJson", ""),
                m3uUrl = root.optString("m3uUrl", ""),
                userAgent = root.optString("userAgent", TestConfig.AUTO_USER_AGENT)
                    .ifBlank { TestConfig.AUTO_USER_AGENT },
                channelFilter = root.optString("channelFilter", ""),
                stopOnFirstWorking = root.optBoolean("stopOnFirstWorking", false),
                streamSampleBytes = root.optInt("streamSampleBytes", TestConfig.DEFAULT_STREAM_SAMPLE_BYTES)
                    .coerceIn(16_384, TestConfig.SAMPLE_2_MB)
            )
        }

        private fun readStringList(arr: JSONArray?): List<String> {
            if (arr == null) return emptyList()
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotEmpty()) out.add(s)
            }
            return out
        }
    }
}
