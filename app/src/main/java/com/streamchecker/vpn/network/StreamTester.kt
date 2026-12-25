package com.streamchecker.vpn.network

import com.streamchecker.vpn.model.PlaylistEntry
import com.streamchecker.vpn.model.StreamCheckResult
import com.streamchecker.vpn.model.TestConfig
import com.streamchecker.vpn.model.XtreamAccountInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import kotlin.math.min

/**
 * Android IPTV stream validator modeled after TiviMate / ExoPlayer's DefaultHttpDataSource:
 * - Uses HTTP/1.1 via HttpURLConnection with explicit cross-scheme redirects & cookie persistence
 * - Defaults to TiviMate UA first and probes alternative IPTV player UAs on HTTP 403 and 884
 * - For Xtream Codes URLs (get.php?username=...&password=...), uses player_api.php + incremental
 *   streaming JSON parsing of get_live_streams (just like TiviMate), avoiding get.php 884/429 blocks
 * - Skips dummy/banner separator channels (e.g. ##### 4K #####) and supports .ts -> .m3u8 fallback
 * - Immediately closes stream sockets to protect single-connection IPTV subscriptions
 */
class StreamTester {

    private val cookieManager = CookieManager(null, CookiePolicy.ACCEPT_ALL)

    @Volatile
    private var lastWorkingUserAgent: String? = null

    @Volatile
    private var cachedPlaylistUrl: String? = null

    @Volatile
    private var cachedChannels: List<PlaylistEntry> = emptyList()

    @Volatile
    private var cachedXtreamInfo: XtreamAccountInfo? = null

    @Volatile
    private var cachedWorkingChannelUrl: String? = null

    fun clearSessionCache() {
        cachedPlaylistUrl = null
        cachedChannels = emptyList()
        cachedXtreamInfo = null
        cachedWorkingChannelUrl = null
        cookieManager.cookieStore.removeAll()
    }

    suspend fun testM3uAndStream(
        m3uUrl: String,
        userAgent: String = TestConfig.AUTO_USER_AGENT,
        channelFilter: String = "",
        maxSampleChannels: Int = 3,
        targetReadBytes: Int = 98_304,
        reuseCachedChannels: Boolean = false
    ): StreamCheckResult = withContext(Dispatchers.IO) {
        val trimmedUrl = m3uUrl.trim()
        val trace = mutableListOf<String>()
        val uaCandidates = buildUserAgentCandidates(userAgent)

        // Direct single stream URL support (.ts / .m3u8 without get.php)
        if (isDirectStreamUrl(trimmedUrl)) {
            val probe = probeWithUaFallback(
                streamUrl = trimmedUrl,
                uaCandidates = uaCandidates,
                targetReadBytes = targetReadBytes,
                trace = trace
            )
            return@withContext StreamCheckResult(
                playlistOk = true,
                playlistHttpCode = probe.httpCode,
                playlistLatencyMs = 0L,
                channelsFound = 1,
                playlistError = null,
                streamOk = probe.ok,
                testedChannelName = "Direct Stream URL",
                streamHttpCode = probe.httpCode,
                streamContentType = probe.contentType,
                streamTtfbMs = probe.ttfbMs,
                streamBytesRead = probe.bytesRead,
                streamSpeedKbps = probe.speedKbps,
                streamFormatDetected = probe.formatDetected,
                streamError = probe.error,
                usedUserAgent = probe.usedUserAgent,
                diagnosticTrace = trace.joinToString("\n")
            )
        }

        val canReuseCached = reuseCachedChannels &&
            cachedPlaylistUrl == trimmedUrl &&
            cachedChannels.isNotEmpty()

        val xtream = parseXtreamCredentials(trimmedUrl)
        var xtreamInfo: XtreamAccountInfo? = if (canReuseCached) cachedXtreamInfo else null
        var resolvedStreamBaseUrl: String? = null
        var activeUa = uaCandidates.first()

        // Skip redundant player_api.php calls when reusing cached channels across a multi-location sweep
        if (xtream != null && !canReuseCached) {
            val apiProbe = fetchXtreamAccountInfo(xtream, uaCandidates, trace)
            if (apiProbe != null) {
                xtreamInfo = apiProbe.info
                cachedXtreamInfo = apiProbe.info
                resolvedStreamBaseUrl = apiProbe.streamBaseUrl
                activeUa = apiProbe.usedUa
                lastWorkingUserAgent = activeUa
                trace.add(
                    "Xtream API OK (${shortUa(activeUa)}): status=${xtreamInfo.status ?: "?"}, " +
                        "active_cons=${xtreamInfo.activeCons ?: "?"}/${xtreamInfo.maxConnections ?: "?"}"
                )
            }
        }

        val playlistStart = System.currentTimeMillis()
        var playlistHttpCode: Int? = 200
        val entries: List<PlaylistEntry>

        if (canReuseCached) {
            entries = cachedChannels
            trace.add("Reusing ${entries.size} cached channel(s) for fast probing")
        } else {
            val playlistResult = fetchPlaylistWithFallback(
                m3uUrl = trimmedUrl,
                xtream = xtream,
                streamBaseUrlOverride = resolvedStreamBaseUrl,
                uaCandidates = prioritizeUa(activeUa, uaCandidates),
                channelFilter = channelFilter,
                trace = trace
            )
            playlistHttpCode = playlistResult.httpCode

            if (!playlistResult.ok) {
                return@withContext StreamCheckResult(
                    playlistOk = false,
                    playlistHttpCode = playlistResult.httpCode,
                    playlistLatencyMs = System.currentTimeMillis() - playlistStart,
                    channelsFound = 0,
                    playlistError = appendConnectionHint(playlistResult.error, xtreamInfo),
                    streamOk = false,
                    testedChannelName = null,
                    streamHttpCode = null,
                    streamContentType = null,
                    streamTtfbMs = 0L,
                    streamBytesRead = 0,
                    streamSpeedKbps = 0,
                    streamFormatDetected = null,
                    streamError = "Skipped (playlist/API blocked)",
                    usedUserAgent = playlistResult.usedUserAgent,
                    xtreamInfo = xtreamInfo,
                    diagnosticTrace = trace.joinToString("\n")
                )
            }

            entries = playlistResult.entries
            activeUa = playlistResult.usedUserAgent ?: activeUa
            if (entries.isNotEmpty()) {
                cachedPlaylistUrl = trimmedUrl
                cachedChannels = entries
            }
        }

        val playlistLatency = System.currentTimeMillis() - playlistStart
        val baseCandidates = selectSampleChannels(
            entries = entries,
            channelFilter = channelFilter,
            limit = maxSampleChannels.coerceIn(1, 5)
        )
        // Put the previously proven working channel first so working locations pass on the very first probe
        val provenUrl = cachedWorkingChannelUrl
        val candidates = if (provenUrl != null) {
            val proven = entries.firstOrNull { it.url == provenUrl }
            if (proven != null) {
                (listOf(proven) + baseCandidates.filterNot { it.url == provenUrl }).take(maxSampleChannels.coerceIn(1, 5))
            } else {
                baseCandidates
            }
        } else {
            baseCandidates
        }

        if (candidates.isEmpty()) {
            return@withContext StreamCheckResult(
                playlistOk = true,
                playlistHttpCode = playlistHttpCode,
                playlistLatencyMs = playlistLatency,
                channelsFound = entries.size,
                playlistError = null,
                streamOk = false,
                testedChannelName = null,
                streamHttpCode = null,
                streamContentType = null,
                streamTtfbMs = 0L,
                streamBytesRead = 0,
                streamSpeedKbps = 0,
                streamFormatDetected = null,
                streamError = "Playlist loaded, but no playable channel URLs were found",
                usedUserAgent = activeUa,
                xtreamInfo = xtreamInfo,
                diagnosticTrace = trace.joinToString("\n")
            )
        }

        if (!canReuseCached) {
            delay(100)
        }

        var lastProbe: MediaProbeResult? = null
        var lastChannel: PlaylistEntry? = null
        val fullOrderedUas = prioritizeUa(activeUa, uaCandidates)
        // During multi-location batch sweeps with a proven working UA, test at most 2 UAs to avoid hammering IP-blocked nodes
        val orderedUas = if (canReuseCached && lastWorkingUserAgent != null && fullOrderedUas.size > 2) {
            fullOrderedUas.take(2)
        } else {
            fullOrderedUas
        }

        val maxChannelsToTry = if (canReuseCached && provenUrl != null) {
            min(candidates.size, 2)
        } else {
            candidates.size
        }

        for (idx in 0 until maxChannelsToTry) {
            val channel = candidates[idx]
            lastChannel = channel
            val probe = probeWithUaFallback(
                streamUrl = channel.url,
                uaCandidates = orderedUas,
                targetReadBytes = targetReadBytes,
                trace = trace
            )
            lastProbe = probe

            if (probe.ok) {
                probe.usedUserAgent?.let { lastWorkingUserAgent = it }
                cachedWorkingChannelUrl = channel.url
                return@withContext StreamCheckResult(
                    playlistOk = true,
                    playlistHttpCode = playlistHttpCode,
                    playlistLatencyMs = playlistLatency,
                    channelsFound = entries.size,
                    playlistError = null,
                    streamOk = true,
                    testedChannelName = channel.title,
                    streamHttpCode = probe.httpCode,
                    streamContentType = probe.contentType,
                    streamTtfbMs = probe.ttfbMs,
                    streamBytesRead = probe.bytesRead,
                    streamSpeedKbps = probe.speedKbps,
                    streamFormatDetected = probe.formatDetected,
                    streamError = null,
                    usedUserAgent = probe.usedUserAgent,
                    xtreamInfo = xtreamInfo,
                    diagnosticTrace = trace.joinToString("\n")
                )
            }

            // If .ts returned 403 or 884, try its .m3u8 HLS sibling once
            if (probe.httpCode == 403 || probe.httpCode == 884) {
                val hlsAlt = deriveHlsAlternative(channel.url)
                if (hlsAlt != null) {
                    delay(140)
                    trace.add("Trying HLS fallback for '${channel.title}'")
                    val hlsProbe = probeMediaStreamHttp1(
                        streamUrl = hlsAlt,
                        userAgent = probe.usedUserAgent ?: orderedUas.first(),
                        targetReadBytes = targetReadBytes,
                        trace = trace
                    )
                    if (hlsProbe.ok) {
                        hlsProbe.usedUserAgent?.let { lastWorkingUserAgent = it }
                        cachedWorkingChannelUrl = hlsAlt
                        return@withContext StreamCheckResult(
                            playlistOk = true,
                            playlistHttpCode = playlistHttpCode,
                            playlistLatencyMs = playlistLatency,
                            channelsFound = entries.size,
                            playlistError = null,
                            streamOk = true,
                            testedChannelName = "${channel.title} (HLS)",
                            streamHttpCode = hlsProbe.httpCode,
                            streamContentType = hlsProbe.contentType,
                            streamTtfbMs = hlsProbe.ttfbMs,
                            streamBytesRead = hlsProbe.bytesRead,
                            streamSpeedKbps = hlsProbe.speedKbps,
                            streamFormatDetected = hlsProbe.formatDetected,
                            streamError = null,
                            usedUserAgent = hlsProbe.usedUserAgent,
                            xtreamInfo = xtreamInfo,
                            diagnosticTrace = trace.joinToString("\n")
                        )
                    }
                }
            }

            // Stop early on provider-wide IP/rate blocks (511 or 429) instead of hammering
            if (probe.httpCode == 511 || probe.httpCode == 429) {
                break
            }

            if (idx < maxChannelsToTry - 1) {
                delay(180)
            }
        }

        StreamCheckResult(
            playlistOk = true,
            playlistHttpCode = playlistHttpCode,
            playlistLatencyMs = playlistLatency,
            channelsFound = entries.size,
            playlistError = null,
            streamOk = false,
            testedChannelName = lastChannel?.title,
            streamHttpCode = lastProbe?.httpCode,
            streamContentType = lastProbe?.contentType,
            streamTtfbMs = lastProbe?.ttfbMs ?: 0L,
            streamBytesRead = lastProbe?.bytesRead ?: 0,
            streamSpeedKbps = lastProbe?.speedKbps ?: 0,
            streamFormatDetected = lastProbe?.formatDetected,
            streamError = appendConnectionHint(lastProbe?.error ?: "Stream probe failed", xtreamInfo),
            usedUserAgent = lastProbe?.usedUserAgent,
            xtreamInfo = xtreamInfo,
            diagnosticTrace = trace.joinToString("\n")
        )
    }

    internal data class XtreamCredentials(
        val baseUrl: String,
        val username: String,
        val password: String,
        val outputExt: String
    )

    internal fun parseXtreamCredentials(url: String): XtreamCredentials? {
        return try {
            val uri = URI(url)
            val path = uri.path.orEmpty()
            val isXtream = path.endsWith("/get.php", ignoreCase = true) ||
                path.equals("get.php", ignoreCase = true) ||
                path.endsWith("/player_api.php", ignoreCase = true) ||
                path.equals("player_api.php", ignoreCase = true)
            if (!isXtream) return null

            val query = uri.rawQuery ?: return null
            val params = query.split("&").mapNotNull { part ->
                val eq = part.indexOf('=')
                if (eq <= 0) null
                else URLDecoder.decode(part.substring(0, eq), "UTF-8").lowercase() to
                    URLDecoder.decode(part.substring(eq + 1), "UTF-8")
            }.toMap()

            val user = params["username"]?.takeIf { it.isNotBlank() } ?: return null
            val pass = params["password"]?.takeIf { it.isNotBlank() } ?: return null
            val output = params["output"]?.lowercase()?.takeIf { it == "ts" || it == "m3u8" } ?: "ts"
            val portPart = if (uri.port != -1) ":${uri.port}" else ""
            val base = "${uri.scheme}://${uri.host}$portPart"
            XtreamCredentials(base, user, pass, output)
        } catch (_: Exception) {
            null
        }
    }

    private data class XtreamApiProbe(
        val info: XtreamAccountInfo,
        val streamBaseUrl: String?,
        val usedUa: String
    )

    private suspend fun fetchXtreamAccountInfo(
        creds: XtreamCredentials,
        uaCandidates: List<String>,
        trace: MutableList<String>
    ): XtreamApiProbe? {
        val apiUrl = "${creds.baseUrl}/player_api.php?username=${creds.username}&password=${creds.password}"
        for ((idx, ua) in uaCandidates.take(4).withIndex()) {
            val resp = openHttp1FollowingRedirects(apiUrl, ua, connectTimeoutMs = 5_000, readTimeoutMs = 5_000)
            try {
                if (resp.code in 200..299 && resp.connection != null) {
                    val body = resp.connection.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(body)
                    val userInfo = json.optJSONObject("user_info")
                    if (userInfo != null) {
                        val info = XtreamAccountInfo(
                            status = userInfo.optString("status", "").takeIf { it.isNotBlank() },
                            activeCons = userInfo.optString("active_cons", "").toIntOrNull(),
                            maxConnections = userInfo.optString("max_connections", "").toIntOrNull(),
                            expDate = userInfo.optString("exp_date", "").takeIf { it.isNotBlank() }
                        )
                        val serverInfo = json.optJSONObject("server_info")
                        val streamBase = buildStreamBaseFromServerInfo(serverInfo, creds.baseUrl)
                        return XtreamApiProbe(info, streamBase, ua)
                    }
                } else {
                    trace.add("player_api.php (${shortUa(ua)}): HTTP ${resp.code ?: "ERR"} ${resp.serverHeader.orEmpty()}".trim())
                    if (resp.code == 429) return null
                }
            } catch (_: Exception) {
                // Non-JSON response; continue
            } finally {
                resp.connection?.disconnect()
            }
            if (idx < 3) delay(160)
        }
        return null
    }

    private fun buildStreamBaseFromServerInfo(serverInfo: JSONObject?, fallbackBase: String): String {
        if (serverInfo == null) return fallbackBase
        val host = serverInfo.optString("url", "").trim()
        if (host.isEmpty()) return fallbackBase
        val proto = serverInfo.optString("server_protocol", "").trim().lowercase()
        return when (proto) {
            "https" -> {
                val port = serverInfo.optString("https_port", "443").trim()
                if (port.isEmpty() || port == "443") "https://$host" else "https://$host:$port"
            }
            "http" -> {
                val port = serverInfo.optString("port", "80").trim()
                if (port.isEmpty() || port == "80") "http://$host" else "http://$host:$port"
            }
            else -> fallbackBase
        }
    }

    private data class PlaylistFetchResult(
        val ok: Boolean,
        val httpCode: Int?,
        val entries: List<PlaylistEntry>,
        val error: String?,
        val usedUserAgent: String?
    )

    private suspend fun fetchPlaylistWithFallback(
        m3uUrl: String,
        xtream: XtreamCredentials?,
        streamBaseUrlOverride: String?,
        uaCandidates: List<String>,
        channelFilter: String,
        trace: MutableList<String>
    ): PlaylistFetchResult {
        // For Xtream accounts, try player_api.php?action=get_live_streams FIRST (just like TiviMate!)
        // because many Cloudflare-fronted panels return HTTP 884 on get.php while player_api.php works.
        if (xtream != null) {
            for ((idx, ua) in uaCandidates.take(3).withIndex()) {
                val liveRes = fetchXtreamLiveStreamsIncremental(
                    creds = xtream,
                    streamBaseUrl = streamBaseUrlOverride ?: xtream.baseUrl,
                    userAgent = ua,
                    channelFilter = channelFilter,
                    trace = trace
                )
                if (liveRes != null && liveRes.ok && liveRes.entries.isNotEmpty()) {
                    lastWorkingUserAgent = ua
                    return liveRes
                }
                if (liveRes != null && liveRes.httpCode != 403 && liveRes.httpCode != 884) {
                    break
                }
                if (idx < 2) delay(450)
            }
        }

        // Standard M3U fetch (primary for non-Xtream URLs, fallback if player_api.php isn't supported)
        var lastResult: PlaylistFetchResult? = null
        for ((idx, ua) in uaCandidates.withIndex()) {
            val res = fetchM3uPlaylistHttp1(m3uUrl, ua, channelFilter, trace)
            lastResult = res
            if (res.ok) {
                lastWorkingUserAgent = ua
                return res
            }
            // Retry alternative UAs on both 403 and 884 (Cloudflare UA block codes)
            if (res.httpCode != 403 && res.httpCode != 884) break
            if (idx < uaCandidates.lastIndex) delay(450)
        }

        return lastResult ?: PlaylistFetchResult(false, null, emptyList(), "Playlist fetch failed", uaCandidates.first())
    }

    /**
     * Incrementally streams player_api.php?action=get_live_streams and extracts complete JSON
     * objects without loading the full 10MB+ array into memory or failing on truncation.
     */
    private fun fetchXtreamLiveStreamsIncremental(
        creds: XtreamCredentials,
        streamBaseUrl: String,
        userAgent: String,
        channelFilter: String,
        trace: MutableList<String>
    ): PlaylistFetchResult? {
        val url = "${creds.baseUrl}/player_api.php?username=${creds.username}&password=${creds.password}&action=get_live_streams"
        val resp = openHttp1FollowingRedirects(url, userAgent, connectTimeoutMs = 10_000, readTimeoutMs = 15_000)
        return try {
            val code = resp.code
            val conn = resp.connection
            if (code == null || conn == null) {
                trace.add("get_live_streams (${shortUa(userAgent)}): ${resp.error ?: "connection error"}")
                return null
            }
            if (code !in 200..299) {
                val detail = detectBlockReason(code, resp.serverHeader, readErrorSnippet(conn))
                trace.add("get_live_streams (${shortUa(userAgent)}): $detail")
                return PlaylistFetchResult(false, code, emptyList(), detail, userAgent)
            }

            // Stream up to 300KB (or 1.5MB if filtering for a specific channel keyword)
            val maxChars = if (channelFilter.isBlank()) 300_000 else 1_500_000
            val sb = StringBuilder()
            val buf = CharArray(8192)
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                while (sb.length < maxChars) {
                    val n = reader.read(buf)
                    if (n <= 0) break
                    sb.append(buf, 0, n)
                }
            }

            val entries = parsePartialXtreamLiveJson(
                rawChunk = sb.toString(),
                streamBaseUrl = streamBaseUrl,
                username = creds.username,
                password = creds.password,
                outputExt = creds.outputExt,
                channelFilter = channelFilter
            )
            if (entries.isEmpty()) {
                trace.add("get_live_streams (${shortUa(userAgent)}): HTTP $code but 0 channels parsed")
                return null
            }
            trace.add("get_live_streams OK (${shortUa(userAgent)}): sampled ${entries.size} live channel(s)")
            PlaylistFetchResult(true, code, entries, null, userAgent)
        } catch (e: Exception) {
            trace.add("get_live_streams (${shortUa(userAgent)}): ${e.message}")
            null
        } finally {
            resp.connection?.disconnect()
        }
    }

    /**
     * Parses complete top-level `{...}` channel objects from a partial (possibly truncated)
     * Xtream Codes `get_live_streams` JSON array chunk.
     */
    internal fun parsePartialXtreamLiveJson(
        rawChunk: String,
        streamBaseUrl: String,
        username: String,
        password: String,
        outputExt: String,
        channelFilter: String,
        maxResults: Int = 50
    ): List<PlaylistEntry> {
        val entries = mutableListOf<PlaylistEntry>()
        val fallbackEntries = mutableListOf<PlaylistEntry>()
        var inString = false
        var escaped = false
        var depth = 0
        var objStart = -1

        for (i in rawChunk.indices) {
            val c = rawChunk[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> {
                    if (depth == 0) objStart = i
                    depth++
                }
                '}' -> {
                    if (depth > 0) {
                        depth--
                        if (depth == 0 && objStart >= 0) {
                            val objText = rawChunk.substring(objStart, i + 1)
                            objStart = -1
                            try {
                                val obj = JSONObject(objText)
                                val streamId = obj.optString("stream_id", "").trim()
                                val name = obj.optString("name", "Channel $streamId").trim()
                                if (streamId.isNotEmpty() && !isDummyChannelName(name)) {
                                    val cat = obj.optString("category_id", "").takeIf { it.isNotBlank() }
                                    val streamUrl = "$streamBaseUrl/live/$username/$password/$streamId.$outputExt"
                                    val entry = PlaylistEntry(title = name, group = cat, url = streamUrl)
                                    if (fallbackEntries.size < maxResults) fallbackEntries.add(entry)
                                    if (channelFilter.isBlank() || matchesFilter(entry, channelFilter)) {
                                        entries.add(entry)
                                        if (entries.size >= maxResults) return entries
                                    }
                                }
                            } catch (_: Exception) {
                                // Ignore malformed object
                            }
                        }
                    }
                }
            }
        }
        return entries.ifEmpty { fallbackEntries }
    }

    private fun fetchM3uPlaylistHttp1(
        m3uUrl: String,
        userAgent: String,
        channelFilter: String,
        trace: MutableList<String>
    ): PlaylistFetchResult {
        val resp = openHttp1FollowingRedirects(m3uUrl, userAgent, connectTimeoutMs = 12_000, readTimeoutMs = 15_000)
        try {
            val code = resp.code
            val conn = resp.connection
            if (code == null || conn == null) {
                val err = resp.error ?: "Connection error"
                trace.add("Playlist (${shortUa(userAgent)}): $err")
                return PlaylistFetchResult(false, null, emptyList(), err, userAgent)
            }
            if (code !in 200..299) {
                val snippet = readErrorSnippet(conn)
                val detail = detectBlockReason(code, resp.serverHeader, snippet)
                trace.add("Playlist (${shortUa(userAgent)}): $detail")
                return PlaylistFetchResult(false, code, emptyList(), detail, userAgent)
            }

            val entries = mutableListOf<PlaylistEntry>()
            val maxEntries = if (channelFilter.isBlank()) 60 else 2500
            val maxLinesToScan = if (channelFilter.isBlank()) 800 else 20_000
            var sawExtM3u = false
            var pendingTitle: String? = null
            var pendingGroup: String? = null
            val firstLines = StringBuilder()

            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                var lineCount = 0
                while (lineCount < maxLinesToScan && entries.size < maxEntries) {
                    val rawLine = reader.readLine() ?: break
                    val line = rawLine.trim()
                    lineCount++

                    if (firstLines.length < 300 && line.isNotEmpty()) {
                        firstLines.append(line).append(' ')
                    }
                    if (line.isEmpty()) continue
                    if (line.startsWith("#EXTM3U", ignoreCase = true)) {
                        sawExtM3u = true
                        continue
                    }
                    if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                        pendingGroup = extractGroupTitle(line)
                        pendingTitle = line.substringAfterLast(',', "").trim()
                            .ifEmpty { "Channel ${entries.size + 1}" }
                        continue
                    }
                    if (line.startsWith("#")) continue

                    if (line.startsWith("http://", ignoreCase = true) ||
                        line.startsWith("https://", ignoreCase = true)
                    ) {
                        val title = pendingTitle ?: "Channel ${entries.size + 1}"
                        val entry = PlaylistEntry(title = title, group = pendingGroup, url = line)
                        pendingTitle = null
                        pendingGroup = null

                        if (!isDummyChannelName(title)) {
                            entries.add(entry)
                            if (channelFilter.isNotBlank() &&
                                matchesFilter(entry, channelFilter) &&
                                entries.count { matchesFilter(it, channelFilter) } >= 6
                            ) {
                                break
                            }
                        }
                    }
                }
            }

            val preview = firstLines.toString()
            if (!sawExtM3u && entries.isEmpty()) {
                val reason = if (looksLikeHtmlOrError(preview)) {
                    "Received HTML/error page instead of M3U: ${preview.take(120)}"
                } else if (preview.isBlank()) {
                    "Empty playlist response (HTTP $code)"
                } else {
                    "Response is not a valid M3U playlist: ${preview.take(120)}"
                }
                trace.add("Playlist (${shortUa(userAgent)}): $reason")
                return PlaylistFetchResult(false, code, emptyList(), reason, userAgent)
            }

            trace.add("Playlist OK (${shortUa(userAgent)}): HTTP $code, sampled ${entries.size} real channel(s)")
            return PlaylistFetchResult(true, code, entries, null, userAgent)
        } catch (e: Exception) {
            val err = "${e.javaClass.simpleName}: ${e.message ?: "playlist error"}"
            trace.add("Playlist (${shortUa(userAgent)}): $err")
            return PlaylistFetchResult(false, null, emptyList(), err, userAgent)
        } finally {
            resp.connection?.disconnect()
        }
    }

    private data class MediaProbeResult(
        val ok: Boolean,
        val httpCode: Int?,
        val contentType: String?,
        val ttfbMs: Long,
        val bytesRead: Int,
        val speedKbps: Int,
        val formatDetected: String?,
        val error: String?,
        val usedUserAgent: String?
    )

    private suspend fun probeWithUaFallback(
        streamUrl: String,
        uaCandidates: List<String>,
        targetReadBytes: Int,
        trace: MutableList<String>
    ): MediaProbeResult {
        var last: MediaProbeResult? = null
        for ((idx, ua) in uaCandidates.withIndex()) {
            val res = probeMediaStreamHttp1(
                streamUrl = streamUrl,
                userAgent = ua,
                targetReadBytes = targetReadBytes,
                trace = trace
            )
            last = res
            if (res.ok) return res
            // Probe alternate User-Agents on HTTP 403 and 884 (WAF User-Agent block codes)
            if (res.httpCode != 403 && res.httpCode != 884) break
            if (idx < uaCandidates.lastIndex) delay(150)
        }
        return last ?: MediaProbeResult(false, null, null, 0, 0, 0, null, "Stream probe failed", uaCandidates.first())
    }

    private fun probeMediaStreamHttp1(
        streamUrl: String,
        userAgent: String,
        targetReadBytes: Int,
        trace: MutableList<String>,
        hlsDepth: Int = 0
    ): MediaProbeResult {
        val startMs = System.currentTimeMillis()
        val resp = openHttp1FollowingRedirects(
            initialUrl = streamUrl,
            userAgent = userAgent,
            connectTimeoutMs = 6_500,
            readTimeoutMs = 7_500
        )

        try {
            val ttfbMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val code = resp.code
            val conn = resp.connection
            if (code == null || conn == null) {
                val err = resp.error ?: "Connection failed"
                trace.add("Stream (${shortUa(userAgent)}): $err")
                return MediaProbeResult(false, null, null, ttfbMs, 0, 0, null, err, userAgent)
            }

            val contentType = conn.contentType
            if (code !in 200..299) {
                val snippet = readErrorSnippet(conn)
                val detail = detectBlockReason(code, resp.serverHeader, snippet)
                val hopNote = if (resp.hops.size > 1) " [hops: ${resp.hops.joinToString(" -> ")}]" else ""
                trace.add("Stream (${shortUa(userAgent)}): $detail$hopNote")
                return MediaProbeResult(
                    ok = false,
                    httpCode = code,
                    contentType = contentType,
                    ttfbMs = ttfbMs,
                    bytesRead = 0,
                    speedKbps = 0,
                    formatDetected = null,
                    error = detail,
                    usedUserAgent = userAgent
                )
            }

            if (contentType != null &&
                (contentType.contains("text/html", ignoreCase = true) ||
                    contentType.contains("application/json", ignoreCase = true))
            ) {
                val snippet = conn.inputStream.bufferedReader().use { it.readText().take(160) }
                    .replace("\n", " ").trim()
                val err = "Server returned $contentType instead of media: $snippet"
                trace.add("Stream (${shortUa(userAgent)}): $err")
                return MediaProbeResult(false, code, contentType, ttfbMs, 0, 0, "HTML/JSON", err, userAgent)
            }

            val readStartMs = System.currentTimeMillis()
            val sampleCap = targetReadBytes.coerceIn(16_384, TestConfig.SAMPLE_2_MB)
            val maxReadMs = TestConfig.maxReadDurationMsForSample(sampleCap)
            val buffer = ByteArray(8192)
            val collected = ByteArray(min(sampleCap, 65_536))
            var collectedLen = 0
            var totalRead = 0

            conn.inputStream.use { input ->
                while (totalRead < sampleCap && (System.currentTimeMillis() - readStartMs) < maxReadMs) {
                    val n = input.read(buffer)
                    if (n <= 0) break
                    if (collectedLen < collected.size) {
                        val toCopy = min(n, collected.size - collectedLen)
                        System.arraycopy(buffer, 0, collected, collectedLen, toCopy)
                        collectedLen += toCopy
                    }
                    totalRead += n
                }
            }

            val readDurationMs = (System.currentTimeMillis() - readStartMs).coerceAtLeast(1L)
            val speedKbps = ((totalRead * 8.0) / readDurationMs).toInt()

            if (totalRead == 0) {
                return MediaProbeResult(
                    ok = false,
                    httpCode = code,
                    contentType = contentType,
                    ttfbMs = ttfbMs,
                    bytesRead = 0,
                    speedKbps = 0,
                    formatDetected = null,
                    error = "HTTP $code but 0 bytes received",
                    usedUserAgent = userAgent
                )
            }

            val headBytes = collected.copyOf(collectedLen)
            val headText = String(headBytes, 0, min(headBytes.size, 512), Charsets.UTF_8)

            if (headText.trimStart().startsWith("#EXTM3U", ignoreCase = true)) {
                if (hlsDepth < 2) {
                    val nextUrl = extractFirstHlsChildUrl(headText, resp.finalUrl)
                    if (nextUrl != null) {
                        conn.disconnect()
                        return probeMediaStreamHttp1(
                            streamUrl = nextUrl,
                            userAgent = userAgent,
                            targetReadBytes = targetReadBytes,
                            trace = trace,
                            hlsDepth = hlsDepth + 1
                        )
                    }
                }
                trace.add("Stream OK (${shortUa(userAgent)}): HLS ${totalRead}B, ${ttfbMs}ms")
                return MediaProbeResult(true, code, contentType, ttfbMs, totalRead, speedKbps, "HLS (#EXTM3U)", null, userAgent)
            }

            if (looksLikeHtmlOrError(headText)) {
                val err = "Stream returned error text: ${headText.replace("\n", " ").take(120)}"
                trace.add("Stream (${shortUa(userAgent)}): $err")
                return MediaProbeResult(false, code, contentType, ttfbMs, totalRead, speedKbps, "Error/HTML", err, userAgent)
            }

            val detectedFormat = detectBinaryMediaFormat(headBytes)
            if (detectedFormat == null && totalRead < 8_192) {
                val err = "Stream ended early (${totalRead}B) with unrecognized format"
                trace.add("Stream (${shortUa(userAgent)}): $err")
                return MediaProbeResult(false, code, contentType, ttfbMs, totalRead, speedKbps, "Unknown", err, userAgent)
            }

            val fmt = detectedFormat ?: "Binary Stream"
            trace.add("Stream OK (${shortUa(userAgent)}): $fmt, ${totalRead / 1024}KB, ${ttfbMs}ms, ${speedKbps}kbps")
            return MediaProbeResult(true, code, contentType, ttfbMs, totalRead, speedKbps, fmt, null, userAgent)
        } catch (e: Exception) {
            val err = "${e.javaClass.simpleName}: ${e.message ?: "stream error"}"
            trace.add("Stream (${shortUa(userAgent)}): $err")
            return MediaProbeResult(
                ok = false,
                httpCode = null,
                contentType = null,
                ttfbMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                bytesRead = 0,
                speedKbps = 0,
                formatDetected = null,
                error = err,
                usedUserAgent = userAgent
            )
        } finally {
            resp.connection?.disconnect()
        }
    }

    private data class Http1Response(
        val code: Int?,
        val connection: HttpURLConnection?,
        val finalUrl: String,
        val serverHeader: String?,
        val hops: List<String>,
        val error: String?
    )

    private fun openHttp1FollowingRedirects(
        initialUrl: String,
        userAgent: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): Http1Response {
        var currentUrl = initialUrl
        val hops = mutableListOf<String>()

        try {
            for (hop in 0..6) {
                val parsedUrl = URL(currentUrl)
                hops.add(parsedUrl.host)
                val conn = (parsedUrl.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    connectTimeout = connectTimeoutMs
                    readTimeout = readTimeoutMs
                    useCaches = false
                    setRequestProperty("User-Agent", userAgent)
                    setRequestProperty("Accept", "*/*")
                    setRequestProperty("Accept-Encoding", "identity")
                    setRequestProperty("Icy-MetaData", "1")
                }

                val uri = parsedUrl.toURI()
                val cookieHeaders = cookieManager.get(uri, emptyMap())
                val cookieList = cookieHeaders["Cookie"]
                if (!cookieList.isNullOrEmpty()) {
                    conn.setRequestProperty("Cookie", cookieList.joinToString("; "))
                }

                val code = conn.responseCode
                try {
                    cookieManager.put(uri, conn.headerFields)
                } catch (_: Exception) {
                }

                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (location.isNullOrBlank()) {
                        return Http1Response(code, null, currentUrl, conn.getHeaderField("Server"), hops, "Redirect without Location")
                    }
                    currentUrl = URI(currentUrl).resolve(location).toString()
                    continue
                }

                return Http1Response(
                    code = code,
                    connection = conn,
                    finalUrl = currentUrl,
                    serverHeader = conn.getHeaderField("Server"),
                    hops = hops,
                    error = null
                )
            }
            return Http1Response(null, null, currentUrl, null, hops, "Too many redirects")
        } catch (e: Exception) {
            return Http1Response(null, null, currentUrl, null, hops, "${e.javaClass.simpleName}: ${e.message ?: "network error"}")
        }
    }

    private fun readErrorSnippet(conn: HttpURLConnection): String? {
        return try {
            val stream = conn.errorStream ?: return null
            stream.bufferedReader().use { it.readText().take(180).replace("\n", " ").trim() }
        } catch (_: Exception) {
            null
        }
    }

    internal fun selectSampleChannels(
        entries: List<PlaylistEntry>,
        channelFilter: String,
        limit: Int
    ): List<PlaylistEntry> {
        val clean = entries.filterNot { isDummyChannelName(it.title) }.ifEmpty { entries }
        val filtered = if (channelFilter.isBlank()) {
            clean
        } else {
            clean.filter { matchesFilter(it, channelFilter) }.ifEmpty { clean }
        }

        val sorted = filtered.sortedByDescending { entry ->
            val u = entry.url.lowercase()
            when {
                u.contains("/live/") && u.endsWith(".ts") -> 4
                u.endsWith(".ts") -> 3
                u.endsWith(".m3u8") -> 2
                else -> 1
            }
        }

        if (sorted.size <= limit) return sorted
        val picked = mutableListOf<PlaylistEntry>()
        picked.add(sorted[0])
        if (limit >= 2) picked.add(sorted[min(5, sorted.lastIndex)])
        if (limit >= 3) picked.add(sorted[min(15, sorted.lastIndex)])
        var cursor = 1
        while (picked.size < limit && cursor < sorted.size) {
            if (sorted[cursor] !in picked) picked.add(sorted[cursor])
            cursor++
        }
        return picked.take(limit)
    }

    internal fun isDummyChannelName(title: String): Boolean {
        val t = title.trim()
        if (t.isEmpty()) return true
        val lower = t.lowercase()
        return t.startsWith("###") ||
            t.startsWith("===") ||
            t.startsWith("***") ||
            t.startsWith("---") ||
            lower.contains("expir") ||
            lower.contains("welcome") ||
            lower.contains("announcement") ||
            lower.startsWith("info:")
    }

    internal fun deriveHlsAlternative(streamUrl: String): String? {
        val lower = streamUrl.lowercase()
        return when {
            lower.endsWith(".ts") -> streamUrl.dropLast(3) + ".m3u8"
            else -> null
        }
    }

    internal fun isDirectStreamUrl(url: String): Boolean {
        val lower = url.lowercase().substringBefore('?')
        return lower.endsWith(".ts") || lower.endsWith(".m3u8") || lower.endsWith(".mp4")
    }

    private fun buildUserAgentCandidates(configuredUa: String): List<String> {
        val trimmed = configuredUa.trim()
        if (trimmed.isNotEmpty() && !trimmed.equals(TestConfig.AUTO_USER_AGENT, ignoreCase = true)) {
            return (listOf(trimmed) + DEFAULT_AUTO_UAS).distinct()
        }
        val base = DEFAULT_AUTO_UAS.toMutableList()
        lastWorkingUserAgent?.let {
            base.remove(it)
            base.add(0, it)
        }
        return base
    }

    private fun prioritizeUa(preferred: String, list: List<String>): List<String> {
        return (listOf(preferred) + list).distinct()
    }

    private fun shortUa(ua: String): String = ua.substringBefore('/').substringBefore(' ').take(16)

    private fun appendConnectionHint(error: String?, info: XtreamAccountInfo?): String {
        val base = error ?: "Unknown error"
        if (info != null && info.activeCons != null && info.maxConnections != null &&
            info.activeCons >= info.maxConnections
        ) {
            return "$base (Account already using ${info.activeCons}/${info.maxConnections} connection — close TiviMate/IPTV app first!)"
        }
        if (info?.status != null && !info.status.equals("Active", ignoreCase = true)) {
            return "$base (Account status: ${info.status})"
        }
        return base
    }

    internal fun detectBinaryMediaFormat(bytes: ByteArray): String? {
        if (bytes.size >= 4) {
            if (isValidMpegTs(bytes)) return "MPEG-TS"
            if (bytes.size >= 8 &&
                bytes[4] == 'f'.code.toByte() &&
                bytes[5] == 't'.code.toByte() &&
                bytes[6] == 'y'.code.toByte() &&
                bytes[7] == 'p'.code.toByte()
            ) return "MP4"
            if (bytes[0] == 0x1A.toByte() &&
                bytes[1] == 0x45.toByte() &&
                bytes[2] == 0xDF.toByte() &&
                bytes[3] == 0xA3.toByte()
            ) return "MKV/WebM"
            if (bytes[0] == 'F'.code.toByte() &&
                bytes[1] == 'L'.code.toByte() &&
                bytes[2] == 'V'.code.toByte()
            ) return "FLV"
        }
        return null
    }

    internal fun isValidMpegTs(bytes: ByteArray): Boolean {
        val packetSize = 188
        if (bytes.size < packetSize * 2) {
            return bytes.isNotEmpty() && bytes[0] == 0x47.toByte()
        }
        val maxOffset = min(packetSize, bytes.size - packetSize * 2)
        for (offset in 0 until maxOffset) {
            if (bytes[offset] == 0x47.toByte() &&
                bytes[offset + packetSize] == 0x47.toByte()
            ) {
                if (offset + packetSize * 2 < bytes.size) {
                    if (bytes[offset + packetSize * 2] == 0x47.toByte()) return true
                } else {
                    return true
                }
            }
        }
        return false
    }

    private fun extractFirstHlsChildUrl(playlistText: String, baseUrl: String): String? {
        val candidate = playlistText.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
            ?: return null
        return try {
            URI(baseUrl).resolve(candidate).toString()
        } catch (_: Exception) {
            candidate
        }
    }

    private fun extractGroupTitle(extinfLine: String): String? {
        val regex = Regex("""group-title="([^"]*)"""", RegexOption.IGNORE_CASE)
        return regex.find(extinfLine)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
    }

    private fun matchesFilter(entry: PlaylistEntry, filter: String): Boolean {
        val q = filter.trim()
        return entry.title.contains(q, ignoreCase = true) ||
            (entry.group?.contains(q, ignoreCase = true) == true)
    }

    private fun looksLikeHtmlOrError(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("<!doctype html") ||
            lower.contains("<html") ||
            lower.contains("cloudflare") ||
            lower.contains("cf-browser-verification") ||
            lower.contains("access denied") ||
            lower.contains("error 1020") ||
            lower.contains("403 forbidden") ||
            lower.contains("not authorized")
    }

    private fun detectBlockReason(code: Int, serverHeader: String?, snippet: String?): String {
        val lower = snippet?.lowercase().orEmpty()
        val isCf = serverHeader?.contains("cloudflare", ignoreCase = true) == true ||
            lower.contains("cloudflare") || lower.contains("cf-ray")
        return when {
            code == 511 -> "HTTP 511 (Provider/Cloudflare blocked this VPN IP on stream)"
            code == 884 -> "HTTP 884 (Provider/Cloudflare rejected User-Agent or get.php endpoint)"
            isCf && code == 403 -> "HTTP 403 (Cloudflare blocked this VPN IP or User-Agent)"
            code == 403 -> "HTTP 403 Forbidden (VPN IP, User-Agent, or active connection limit)"
            code == 401 -> "HTTP 401 Unauthorized (credentials rejected)"
            code == 451 -> "HTTP 451 Geo-blocked / unavailable"
            code == 429 -> "HTTP 429 Too Many Requests (rate limited)"
            code == 509 -> "HTTP 509 Connection limit reached"
            code in 500..599 -> "HTTP $code Server error"
            !snippet.isNullOrBlank() -> "HTTP $code: ${snippet.take(100)}"
            else -> "HTTP $code"
        }
    }

    companion object {
        val DEFAULT_AUTO_UAS = listOf(
            "TiviMate/4.7.0 (Android)",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
            "IPTVSmartersPro",
            "Lavf/60.3.100",
            "ExoPlayerLib/2.19.1",
            "Dalvik/2.1.0 (Linux; U; Android 14)",
            "VLC/3.0.20 LibVLC/3.0.20"
        )
    }
}
