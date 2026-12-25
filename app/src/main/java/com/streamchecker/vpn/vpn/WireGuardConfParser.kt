package com.streamchecker.vpn.vpn

import com.streamchecker.vpn.model.ParsedWireGuardConf
import com.streamchecker.vpn.model.VpnServer
import com.streamchecker.vpn.model.VpnVendor
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Parses standard WireGuard .conf files and .zip archives containing multiple .conf files,
 * and automatically identifies known VPN vendors (Surfshark, NordVPN, Mullvad, IVPN) vs Custom.
 */
object WireGuardConfParser {

    private val RAW_KEY_REGEX = Regex("""^[A-Za-z0-9+/]{42,43}=?$""")

    fun isRawPrivateKey(input: String): Boolean = RAW_KEY_REGEX.matches(input.trim())

    fun looksLikeConf(input: String): Boolean {
        val lower = input.lowercase()
        return lower.contains("[interface]") ||
            lower.contains("privatekey") ||
            lower.contains("[peer]")
    }

    fun parseConf(content: String, filenameHint: String = "Imported"): ParsedWireGuardConf? {
        var section = ""
        var privateKey: String? = null
        var address: String? = null
        var dns: String? = null
        var mtu: Int? = null
        var publicKey: String? = null
        var presharedKey: String? = null
        var endpointHost: String? = null
        var endpointPort: Int? = null

        for (rawLine in content.lineSequence()) {
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty()) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length - 1).trim().lowercase()
                continue
            }
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim().lowercase()
            val value = line.substring(eq + 1).trim()
            if (value.isEmpty()) continue

            when (section) {
                "interface", "" -> when (key) {
                    "privatekey" -> privateKey = value
                    "address" -> address = pickIpv4Address(value)
                    "dns" -> dns = value
                    "mtu" -> mtu = value.toIntOrNull()
                }
                "peer" -> when (key) {
                    "publickey" -> publicKey = value
                    "presharedkey" -> presharedKey = value
                    "endpoint" -> {
                        val parsedEp = parseEndpoint(value)
                        endpointHost = parsedEp?.first
                        endpointPort = parsedEp?.second
                    }
                }
            }
        }

        if (privateKey == null && publicKey == null && endpointHost == null) {
            return null
        }

        val label = cleanLabelFromFilename(filenameHint, endpointHost)
        val vendor = detectVendor(endpointHost, address, dns, filenameHint)

        return ParsedWireGuardConf(
            label = label,
            privateKey = privateKey,
            address = address,
            dns = dns,
            mtu = mtu,
            publicKey = publicKey,
            presharedKey = presharedKey,
            endpointHost = endpointHost,
            endpointPort = endpointPort,
            detectedVendor = vendor
        )
    }

    fun parseZipArchive(inputStream: InputStream): List<ParsedWireGuardConf> {
        val results = mutableListOf<ParsedWireGuardConf>()
        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.endsWith(".conf", ignoreCase = true) &&
                    !entry.name.contains("__MACOSX")
                ) {
                    val bytes = zis.readBytes()
                    val text = String(bytes, Charsets.UTF_8)
                    val baseName = entry.name.substringAfterLast('/')
                    parseConf(text, baseName)?.let { results.add(it) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return results.sortedBy { it.label.lowercase() }
    }

    fun detectVendor(
        endpointHost: String?,
        address: String?,
        dns: String?,
        filenameHint: String? = null
    ): VpnVendor {
        val ep = endpointHost?.lowercase().orEmpty()
        val addr = address?.lowercase().orEmpty()
        val d = dns?.lowercase().orEmpty()
        val fn = filenameHint?.lowercase().orEmpty()

        return when {
            ep.contains("surfshark.com") ||
                d.contains("162.252.172.57") ||
                addr.startsWith("10.14.0.") ||
                fn.contains("surfshark") -> VpnVendor.SURFSHARK

            ep.contains("nordvpn.com") ||
                d.contains("103.86.96.100") ||
                addr.startsWith("10.5.0.") ||
                fn.contains("nordvpn") || fn.contains("nordlynx") -> VpnVendor.NORDVPN

            ep.contains("mullvad.net") ||
                d.contains("10.64.0.1") ||
                fn.contains("mullvad") ||
                Regex("""^10\.(6[4-9]|7[0-9])\.""").containsMatchIn(addr) -> VpnVendor.MULLVAD

            ep.contains("ivpn.net") ||
                d.contains("172.16.0.1") ||
                fn.contains("ivpn") -> VpnVendor.IVPN

            else -> VpnVendor.CUSTOM
        }
    }

    fun toCustomVpnServer(conf: ParsedWireGuardConf): VpnServer? {
        val host = conf.endpointHost?.takeIf { it.isNotBlank() } ?: return null
        val pub = conf.publicKey?.takeIf { it.isNotBlank() } ?: return null
        val port = conf.endpointPort ?: 51820
        return VpnServer(
            vendor = VpnVendor.CUSTOM,
            id = "${conf.label}@$host:$port",
            country = conf.label,
            countryCode = "",
            city = host,
            region = "Imported",
            endpointHost = host,
            endpointPort = port,
            pubKey = pub,
            load = 0,
            privateKeyOverride = conf.privateKey,
            addressOverride = conf.address,
            dnsOverride = conf.dns,
            presharedKey = conf.presharedKey,
            mtu = conf.mtu ?: 1280
        )
    }

    /**
     * WireGuard Android GoBackend handles comma-separated IPv4/IPv6 addresses cleanly,
     * but keeping IPv4-first (e.g. "10.66.1.2/32") prevents IPv6 routing issues on IPv4-only mobile networks.
     */
    private fun pickIpv4Address(raw: String): String {
        val parts = raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val ipv4 = parts.firstOrNull { !it.contains(":") }
        return ipv4 ?: parts.firstOrNull().orEmpty()
    }

    private fun parseEndpoint(raw: String): Pair<String, Int>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("[")) {
            val endBracket = trimmed.indexOf(']')
            if (endBracket <= 1) return null
            val host = trimmed.substring(1, endBracket)
            val port = trimmed.substring(endBracket + 1).removePrefix(":").toIntOrNull() ?: 51820
            return host to port
        }
        val colon = trimmed.lastIndexOf(':')
        if (colon <= 0) return trimmed to 51820
        val host = trimmed.substring(0, colon).trim()
        val port = trimmed.substring(colon + 1).trim().toIntOrNull() ?: 51820
        return host to port
    }

    private fun cleanLabelFromFilename(filename: String, endpointHost: String?): String {
        val base = filename.substringAfterLast('/').substringBeforeLast('.').trim()
        if (base.isNotEmpty() && !base.equals("Imported", ignoreCase = true)) {
            return base
        }
        return endpointHost ?: "Custom WireGuard"
    }
}
