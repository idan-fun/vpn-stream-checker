package com.streamchecker.vpn.vpn

import android.content.Context
import com.streamchecker.vpn.model.VpnServer
import com.streamchecker.vpn.model.VpnVendor
import com.streamchecker.vpn.storage.PrefsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Retrieves, normalizes, and caches live WireGuard server locations for each supported VPN vendor
 * (Surfshark, NordVPN, Mullvad, IVPN) as well as user-imported Custom .conf/.zip profiles.
 */
class VpnServerCatalog(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()
) {

    private val memoryCache = ConcurrentHashMap<VpnVendor, List<VpnServer>>()

    fun loadCachedServers(context: Context, vendor: VpnVendor): List<VpnServer> {
        memoryCache[vendor]?.takeIf { it.isNotEmpty() }?.let { return it }
        val raw = PrefsStore(context).getCachedCatalogJson(vendor)
        if (raw.isBlank()) return emptyList()
        return try {
            val parsed = deserializeCompactServers(raw, vendor)
            if (parsed.isNotEmpty()) memoryCache[vendor] = parsed
            parsed
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun clearMemoryCache(vendor: VpnVendor? = null) {
        if (vendor == null) memoryCache.clear() else memoryCache.remove(vendor)
    }

    fun saveCustomServers(context: Context, servers: List<VpnServer>) {
        val sorted = servers.sortedBy { it.displayName().lowercase() }
        memoryCache[VpnVendor.CUSTOM] = sorted
        val json = serializeCompactServers(sorted)
        PrefsStore(context).setCachedCatalogJson(VpnVendor.CUSTOM, json, System.currentTimeMillis())
    }

    suspend fun fetchServers(
        vendor: VpnVendor,
        context: Context? = null,
        forceRefresh: Boolean = true
    ): List<VpnServer> = withContext(Dispatchers.IO) {
        if (vendor == VpnVendor.CUSTOM) {
            return@withContext if (context != null) loadCachedServers(context, VpnVendor.CUSTOM)
            else memoryCache[VpnVendor.CUSTOM].orEmpty()
        }

        if (!forceRefresh) {
            memoryCache[vendor]?.takeIf { it.isNotEmpty() }?.let { return@withContext it }
            if (context != null) {
                loadCachedServers(context, vendor).takeIf { it.isNotEmpty() }?.let { return@withContext it }
            }
        }

        try {
            val fresh = when (vendor) {
                VpnVendor.SURFSHARK -> parseSurfsharkJson(httpGet(SURFSHARK_URL))
                VpnVendor.NORDVPN -> parseNordVpnJson(httpGet(NORDVPN_URL))
                VpnVendor.MULLVAD -> parseMullvadJson(httpGet(MULLVAD_URL))
                VpnVendor.IVPN -> parseIvpnJson(httpGet(IVPN_URL))
                VpnVendor.CUSTOM -> emptyList()
            }
            if (fresh.isEmpty()) {
                throw IllegalStateException("${vendor.displayName} server list was empty")
            }
            memoryCache[vendor] = fresh
            if (context != null) {
                PrefsStore(context).setCachedCatalogJson(
                    vendor,
                    serializeCompactServers(fresh),
                    System.currentTimeMillis()
                )
            }
            fresh
        } catch (e: Exception) {
            val fallback = if (context != null) loadCachedServers(context, vendor) else memoryCache[vendor].orEmpty()
            if (fallback.isNotEmpty()) fallback else throw e
        }
    }

    private fun httpGet(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "Mozilla/5.0")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code} from server directory")
            }
            return resp.body?.string().orEmpty()
        }
    }

    internal fun parseSurfsharkJson(jsonText: String): List<VpnServer> {
        val arr = JSONArray(jsonText)
        val byHost = LinkedHashMap<String, VpnServer>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val type = obj.optString("type", "")
            if (type.isNotEmpty() && !type.equals("generic", ignoreCase = true)) continue
            val pubKey = obj.optString("pubKey", "").trim()
            val connName = obj.optString("connectionName", "").trim()
            val country = obj.optString("country", "").trim()
            val countryCode = obj.optString("countryCode", "").trim()
            val city = obj.optString("location", "").trim()
            val region = obj.optString("region", "").trim()
            val load = obj.optInt("load", 50)
            val coords = obj.optJSONObject("coordinates")
            val lat = coords?.optDouble("latitude", Double.NaN)?.takeIf { !it.isNaN() }
            val lon = coords?.optDouble("longitude", Double.NaN)?.takeIf { !it.isNaN() }
            if (pubKey.isNotEmpty() && connName.isNotEmpty() && country.isNotEmpty()) {
                val server = VpnServer(
                    vendor = VpnVendor.SURFSHARK,
                    id = connName,
                    country = country,
                    countryCode = countryCode,
                    city = city,
                    region = region,
                    endpointHost = connName,
                    endpointPort = VpnVendor.SURFSHARK.defaultPort,
                    pubKey = pubKey,
                    load = load,
                    latitude = lat,
                    longitude = lon
                )
                val existing = byHost[connName.lowercase()]
                if (existing == null || server.load < existing.load) {
                    byHost[connName.lowercase()] = server
                }
            }
        }
        return sortServers(byHost.values)
    }

    /**
     * Parses NordVPN NordLynx servers and picks the lowest-load server per unique (country, city)
     * so users get a clean list of every available NordVPN city without 6,000 duplicates.
     */
    internal fun parseNordVpnJson(jsonText: String): List<VpnServer> {
        val arr = JSONArray(jsonText)
        val bestByCity = LinkedHashMap<String, VpnServer>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val status = obj.optString("status", "online")
            if (!status.equals("online", ignoreCase = true)) continue

            val hostname = obj.optString("hostname", "").trim()
            val stationIp = obj.optString("station", "").trim()
            val load = obj.optInt("load", 50)

            val locations = obj.optJSONArray("locations") ?: continue
            val loc0 = locations.optJSONObject(0) ?: continue
            val lat = loc0.optDouble("latitude", Double.NaN).takeIf { !it.isNaN() }
            val lon = loc0.optDouble("longitude", Double.NaN).takeIf { !it.isNaN() }
            val countryObj = loc0.optJSONObject("country") ?: continue
            val country = countryObj.optString("name", "").trim()
            val countryCode = countryObj.optString("code", "").trim()
            val city = countryObj.optJSONObject("city")?.optString("name", "")?.trim().orEmpty()
            if (country.isEmpty()) continue

            var pubKey = ""
            val techs = obj.optJSONArray("technologies")
            if (techs != null) {
                for (t in 0 until techs.length()) {
                    val tech = techs.optJSONObject(t) ?: continue
                    if (tech.optString("identifier").equals("wireguard_udp", ignoreCase = true)) {
                        val meta = tech.optJSONArray("metadata") ?: continue
                        for (m in 0 until meta.length()) {
                            val mObj = meta.optJSONObject(m) ?: continue
                            if (mObj.optString("name").equals("public_key", ignoreCase = true)) {
                                pubKey = mObj.optString("value", "").trim()
                                break
                            }
                        }
                    }
                }
            }
            if (pubKey.isEmpty()) continue

            val endpoint = stationIp.ifEmpty { hostname }
            if (endpoint.isEmpty()) continue

            val cityKey = "${country.lowercase()}|${city.lowercase()}"
            val server = VpnServer(
                vendor = VpnVendor.NORDVPN,
                id = hostname.ifEmpty { endpoint },
                country = country,
                countryCode = countryCode,
                city = city,
                region = inferRegionFromCountryCode(countryCode),
                endpointHost = endpoint,
                endpointPort = VpnVendor.NORDVPN.defaultPort,
                pubKey = pubKey,
                load = load,
                latitude = lat,
                longitude = lon
            )
            val existing = bestByCity[cityKey]
            if (existing == null || server.load < existing.load) {
                bestByCity[cityKey] = server
            }
        }
        return sortServers(bestByCity.values)
    }

    /**
     * Parses Mullvad active WireGuard relays and selects one relay per unique (country, city)
     * (preferring Mullvad-owned 10Gbps relays).
     */
    internal fun parseMullvadJson(jsonText: String): List<VpnServer> {
        val arr = JSONArray(jsonText)
        val bestByCity = LinkedHashMap<String, VpnServer>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (!obj.optBoolean("active", false)) continue
            val pubKey = obj.optString("pubkey", "").trim()
            val ipv4 = obj.optString("ipv4_addr_in", "").trim()
            val fqdn = obj.optString("fqdn", "").trim()
            val hostname = obj.optString("hostname", "").trim()
            val country = obj.optString("country_name", "").trim()
            val countryCode = obj.optString("country_code", "").trim().uppercase()
            val city = obj.optString("city_name", "").trim()
            val owned = obj.optBoolean("owned", false)
            val lat = obj.optDouble("latitude", Double.NaN).takeIf { !it.isNaN() }
            val lon = obj.optDouble("longitude", Double.NaN).takeIf { !it.isNaN() }
            if (pubKey.isEmpty() || country.isEmpty()) continue

            val endpoint = ipv4.ifEmpty { fqdn }
            if (endpoint.isEmpty()) continue

            val cityKey = "${country.lowercase()}|${city.lowercase()}"
            val pseudoLoad = if (owned) 10 else 30
            val server = VpnServer(
                vendor = VpnVendor.MULLVAD,
                id = hostname.ifEmpty { endpoint },
                country = country,
                countryCode = countryCode,
                city = city,
                region = inferRegionFromCountryCode(countryCode),
                endpointHost = endpoint,
                endpointPort = VpnVendor.MULLVAD.defaultPort,
                pubKey = pubKey,
                load = pseudoLoad,
                latitude = lat,
                longitude = lon
            )
            val existing = bestByCity[cityKey]
            if (existing == null || server.load < existing.load) {
                bestByCity[cityKey] = server
            }
        }
        return sortServers(bestByCity.values)
    }

    /**
     * Parses IVPN v5 servers.json WireGuard gateways, selecting the lowest-load host per city.
     */
    internal fun parseIvpnJson(jsonText: String): List<VpnServer> {
        val root = JSONObject(jsonText)
        val wgArr = root.optJSONArray("wireguard") ?: return emptyList()
        val bestByCity = LinkedHashMap<String, VpnServer>()
        for (i in 0 until wgArr.length()) {
            val group = wgArr.optJSONObject(i) ?: continue
            val country = group.optString("country", "").trim()
            val countryCode = group.optString("country_code", "").trim().uppercase()
            val city = group.optString("city", "").trim()
            val lat = group.optDouble("latitude", Double.NaN).takeIf { !it.isNaN() }
            val lon = group.optDouble("longitude", Double.NaN).takeIf { !it.isNaN() }
            val hosts = group.optJSONArray("hosts") ?: continue
            if (country.isEmpty()) continue

            for (h in 0 until hosts.length()) {
                val hostObj = hosts.optJSONObject(h) ?: continue
                val pubKey = hostObj.optString("public_key", "").trim()
                val ip = hostObj.optString("host", "").trim()
                val hostname = hostObj.optString("hostname", "").trim()
                val load = hostObj.optDouble("load", 50.0).toInt()
                if (pubKey.isEmpty()) continue
                val endpoint = ip.ifEmpty { hostname }
                if (endpoint.isEmpty()) continue

                val cityKey = "${country.lowercase()}|${city.lowercase()}"
                val server = VpnServer(
                    vendor = VpnVendor.IVPN,
                    id = hostname.ifEmpty { endpoint },
                    country = country,
                    countryCode = countryCode,
                    city = city,
                    region = inferRegionFromCountryCode(countryCode),
                    endpointHost = endpoint,
                    endpointPort = VpnVendor.IVPN.defaultPort,
                    pubKey = pubKey,
                    load = load,
                    latitude = lat,
                    longitude = lon
                )
                val existing = bestByCity[cityKey]
                if (existing == null || server.load < existing.load) {
                    bestByCity[cityKey] = server
                }
            }
        }
        return sortServers(bestByCity.values)
    }

    fun oneServerPerCountry(servers: List<VpnServer>): List<VpnServer> {
        return servers
            .groupBy { it.country.lowercase() }
            .values
            .mapNotNull { group -> group.minByOrNull { it.load } }
            .sortedBy { it.country.lowercase() }
    }

    fun findServer(query: String, servers: List<VpnServer>): VpnServer? {
        val q = query.trim()
        if (q.isEmpty()) return null
        val qLower = q.lowercase()
        val alias = ALIASES[qLower]

        servers.firstOrNull { it.id.equals(q, ignoreCase = true) }?.let { return it }
        servers.firstOrNull { it.endpointHost.equals(q, ignoreCase = true) }?.let { return it }
        servers.filter {
            it.displayName().equals(q, ignoreCase = true) ||
                "${it.country} - ${it.city}".equals(q, ignoreCase = true)
        }.minByOrNull { it.load }?.let { return it }
        servers.filter { it.city.equals(q, ignoreCase = true) }
            .minByOrNull { it.load }?.let { return it }
        servers.filter {
            it.country.equals(q, ignoreCase = true) ||
                (alias != null && it.country.equals(alias, ignoreCase = true)) ||
                it.countryCode.equals(q, ignoreCase = true)
        }.minByOrNull { it.load }?.let { return it }
        return servers.filter {
            it.country.contains(qLower, ignoreCase = true) ||
                it.city.contains(qLower, ignoreCase = true) ||
                it.id.contains(qLower, ignoreCase = true)
        }.minByOrNull { it.load }
    }

    internal fun serializeCompactServers(servers: List<VpnServer>): String {
        val arr = JSONArray()
        for (s in servers) {
            arr.put(
                JSONObject().apply {
                    put("id", s.id)
                    put("country", s.country)
                    put("cc", s.countryCode)
                    put("city", s.city)
                    put("region", s.region)
                    put("host", s.endpointHost)
                    put("port", s.endpointPort)
                    put("pub", s.pubKey)
                    put("load", s.load)
                    s.privateKeyOverride?.let { put("priv", it) }
                    s.addressOverride?.let { put("addr", it) }
                    s.dnsOverride?.let { put("dns", it) }
                    s.presharedKey?.let { put("psk", it) }
                    put("mtu", s.mtu)
                    s.latitude?.let { put("lat", it) }
                    s.longitude?.let { put("lon", it) }
                }
            )
        }
        return arr.toString()
    }

    internal fun deserializeCompactServers(jsonText: String, vendor: VpnVendor): List<VpnServer> {
        val arr = JSONArray(jsonText)
        val out = mutableListOf<VpnServer>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val host = o.optString("host", "").trim()
            val pub = o.optString("pub", "").trim()
            if (host.isEmpty() || pub.isEmpty()) continue
            val lat = if (o.has("lat")) o.optDouble("lat", Double.NaN).takeIf { !it.isNaN() } else null
            val lon = if (o.has("lon")) o.optDouble("lon", Double.NaN).takeIf { !it.isNaN() } else null
            out.add(
                VpnServer(
                    vendor = vendor,
                    id = o.optString("id", host),
                    country = o.optString("country", host),
                    countryCode = o.optString("cc", ""),
                    city = o.optString("city", ""),
                    region = o.optString("region", ""),
                    endpointHost = host,
                    endpointPort = o.optInt("port", vendor.defaultPort),
                    pubKey = pub,
                    load = o.optInt("load", 0),
                    privateKeyOverride = o.optString("priv", "").takeIf { it.isNotBlank() },
                    addressOverride = o.optString("addr", "").takeIf { it.isNotBlank() },
                    dnsOverride = o.optString("dns", "").takeIf { it.isNotBlank() },
                    presharedKey = o.optString("psk", "").takeIf { it.isNotBlank() },
                    mtu = o.optInt("mtu", 1280),
                    latitude = lat,
                    longitude = lon
                )
            )
        }
        return out
    }

    private fun sortServers(servers: Collection<VpnServer>): List<VpnServer> =
        servers.sortedWith(
            compareBy<VpnServer> { it.country.lowercase() }
                .thenBy { it.city.lowercase() }
        )

    private fun inferRegionFromCountryCode(cc: String): String {
        val code = cc.uppercase()
        return when (code) {
            "AL", "AD", "AT", "BA", "BE", "BG", "CH", "CY", "CZ", "DE", "DK", "EE", "ES", "FI",
            "FR", "GB", "GR", "HR", "HU", "IE", "IS", "IT", "LI", "LT", "LU", "LV", "MD", "ME",
            "MK", "MT", "NL", "NO", "PL", "PT", "RO", "RS", "SE", "SI", "SK", "UA", "UK" -> "Europe"

            "AR", "BO", "BR", "CA", "CL", "CO", "CR", "EC", "MX", "PA", "PE", "PR", "US", "UY", "VE" -> "Americas"

            "AU", "BD", "HK", "ID", "IN", "JP", "KH", "KR", "MY", "NZ", "PH", "SG", "TH", "TW", "VN" -> "Asia Pacific"

            "AE", "DZ", "EG", "GE", "IL", "MA", "NG", "TR", "ZA" -> "Middle East and Africa"

            else -> "Global"
        }
    }

    companion object {
        const val SURFSHARK_URL = "https://api.surfshark.com/v4/server/clusters/all"
        const val NORDVPN_URL =
            "https://api.nordvpn.com/v1/servers?limit=1500&filters[servers_technologies][identifier]=wireguard_udp&fields[servers.hostname]&fields[servers.station]&fields[servers.load]&fields[servers.status]&fields[servers.locations]&fields[servers.technologies]"
        const val MULLVAD_URL = "https://api.mullvad.net/www/relays/wireguard/"
        const val IVPN_URL = "https://api.ivpn.net/v5/servers.json"

        private val ALIASES = mapOf(
            "uk" to "United Kingdom",
            "usa" to "United States",
            "us" to "United States",
            "uae" to "United Arab Emirates",
            "czechia" to "Czech Republic",
            "holland" to "Netherlands"
        )
    }
}
