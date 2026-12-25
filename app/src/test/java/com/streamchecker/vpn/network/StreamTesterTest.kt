package com.streamchecker.vpn.network

import com.streamchecker.vpn.model.TestConfig
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StreamTesterTest {

    private lateinit var server: MockWebServer
    private lateinit var tester: StreamTester

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tester = StreamTester()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun buildMpegTsBytes(packetCount: Int = 120): ByteArray {
        val data = ByteArray(packetCount * 188)
        for (i in 0 until packetCount) {
            data[i * 188] = 0x47
            data[i * 188 + 1] = 0x40
            data[i * 188 + 2] = 0x00
            data[i * 188 + 3] = 0x10
        }
        return data
    }

    @Test
    fun xtreamUsesPlayerApiLiveStreamsWhenGetPhpReturns884() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val tsBytes = buildMpegTsBytes(140)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val ua = request.getHeader("User-Agent").orEmpty()
                // Simulate World 8K: non-TiviMate UAs and get.php always return HTTP 884
                if (!ua.contains("TiviMate", ignoreCase = true)) {
                    return MockResponse().setResponseCode(884).setHeader("Server", "cloudflare")
                }
                return when {
                    path.startsWith("/get.php") -> MockResponse().setResponseCode(884).setHeader("Server", "cloudflare")
                    path.contains("action=get_live_streams") -> MockResponse()
                        .setResponseCode(200)
                        // Intentionally truncated JSON array to verify incremental streaming parser!
                        .setBody(
                            """[{"name":"##### 4K HEADER #####","stream_id":100},{"name":"UK: Sport HD","stream_id":202},{"name":"TRUNCATED"""
                        )

                    path.startsWith("/player_api.php") -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"user_info":{"status":"Active","active_cons":"0","max_connections":"1"}}""")

                    path == "/live/u/p/202.ts" -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "video/mp2t")
                        .setBody(Buffer().write(tsBytes))

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val result = tester.testM3uAndStream(
            m3uUrl = "$baseUrl/get.php?username=u&password=p&type=m3u_plus&output=ts",
            userAgent = TestConfig.AUTO_USER_AGENT,
            targetReadBytes = 16_384
        )
        assertTrue(result.playlistOk)
        assertTrue(result.streamOk)
        assertTrue(result.overallPass)
        assertEquals("UK: Sport HD", result.testedChannelName)
        assertEquals("MPEG-TS", result.streamFormatDetected)
        assertTrue(result.usedUserAgent!!.contains("TiviMate"))
    }

    @Test
    fun reportsHttp511AsVpnIpBlockOnStream() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("action=get_live_streams") -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""[{"name":"Real Channel","stream_id":555}]""")
                    path.startsWith("/player_api.php") -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"user_info":{"status":"Active","active_cons":"0","max_connections":"1"}}""")
                    path.startsWith("/live/") -> MockResponse()
                        .setResponseCode(511)
                        .setHeader("Server", "cloudflare")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val result = tester.testM3uAndStream(
            m3uUrl = "$baseUrl/get.php?username=u&password=p&type=m3u_plus&output=ts"
        )
        assertTrue(result.playlistOk)
        assertFalse(result.streamOk)
        assertEquals(511, result.streamHttpCode)
        assertTrue(result.streamError!!.contains("511"))
    }

    @Test
    fun autoProbesUserAgentWhenFirstReturns403Or884() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val tsBytes = buildMpegTsBytes(120)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val ua = request.getHeader("User-Agent").orEmpty()
                return when (request.path) {
                    "/playlist.m3u" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("#EXTM3U\n#EXTINF:-1,Live Channel 1\n$baseUrl/live/u/p/1.ts\n")

                    "/live/u/p/1.ts" -> {
                        if (ua.contains("IPTVSmartersPro", ignoreCase = true)) {
                            MockResponse().setResponseCode(200).setBody(Buffer().write(tsBytes))
                        } else {
                            MockResponse().setResponseCode(884)
                        }
                    }

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val result = tester.testM3uAndStream(
            m3uUrl = "$baseUrl/playlist.m3u",
            userAgent = TestConfig.AUTO_USER_AGENT,
            targetReadBytes = 16_384
        )
        assertTrue(result.overallPass)
        assertEquals("IPTVSmartersPro", result.usedUserAgent)
    }

    @Test
    fun skipsDummyBannerChannelsAndTestsRealStream() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val tsBytes = buildMpegTsBytes(120)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/playlist.m3u" -> MockResponse()
                        .setResponseCode(200)
                        .setBody(
                            """
                            #EXTM3U
                            #EXTINF:-1,### STRONG 8K WELCOME ###
                            $baseUrl/live/u/p/banner.ts
                            #EXTINF:-1,=== EXPIRATION INFO ===
                            $baseUrl/live/u/p/info.ts
                            #EXTINF:-1,Real Sports HD
                            $baseUrl/live/u/p/real.ts
                            """.trimIndent()
                        )

                    "/live/u/p/banner.ts", "/live/u/p/info.ts" -> MockResponse().setResponseCode(403)
                    "/live/u/p/real.ts" -> MockResponse().setResponseCode(200).setBody(Buffer().write(tsBytes))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val result = tester.testM3uAndStream("$baseUrl/playlist.m3u", maxSampleChannels = 1, targetReadBytes = 16_384)
        assertTrue(result.overallPass)
        assertEquals("Real Sports HD", result.testedChannelName)
    }

    @Test
    fun fallsBackFromTs403ToHlsM3u8() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val tsBytes = buildMpegTsBytes(120)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/playlist.m3u" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("#EXTM3U\n#EXTINF:-1,HLS Preferred Channel\n$baseUrl/live/u/p/99.ts\n")

                    "/live/u/p/99.ts" -> MockResponse().setResponseCode(403)
                    "/live/u/p/99.m3u8" -> MockResponse().setResponseCode(200).setBody("#EXTM3U\n#EXTINF:5.0,\nseg1.ts\n")
                    "/live/u/p/seg1.ts" -> MockResponse().setResponseCode(200).setBody(Buffer().write(tsBytes))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val result = tester.testM3uAndStream(
            m3uUrl = "$baseUrl/playlist.m3u",
            userAgent = "TiviMate/4.7.0 (Android)",
            maxSampleChannels = 1,
            targetReadBytes = 16_384
        )
        assertTrue(result.overallPass)
        assertEquals("MPEG-TS", result.streamFormatDetected)
        assertTrue(result.testedChannelName!!.contains("(HLS)"))
    }

    @Test
    fun xtreamActiveConnectionLimitAddsClearWarning() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("action=get_live_streams") -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""[{"name":"Ch1","stream_id":1}]""")
                    path.startsWith("/player_api.php") -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"user_info":{"status":"Active","active_cons":"1","max_connections":"1"}}""")
                    else -> MockResponse().setResponseCode(403)
                }
            }
        }

        val result = tester.testM3uAndStream(
            m3uUrl = "$baseUrl/get.php?username=u&password=p&type=m3u_plus&output=ts",
            userAgent = "TiviMate/4.7.0 (Android)",
            maxSampleChannels = 1
        )
        assertTrue(result.playlistOk)
        assertFalse(result.streamOk)
        assertTrue(result.streamError!!.contains("1/1 connection"))
    }

    @Test
    fun respectsLargerSampleSizeUpToOneMegabyte() = runTest {
        assertEquals("96 KB", TestConfig.formatSampleSizeLabel(TestConfig.SAMPLE_96_KB))
        assertEquals("512 KB", TestConfig.formatSampleSizeLabel(TestConfig.SAMPLE_512_KB))
        assertEquals("1 MB", TestConfig.formatSampleSizeLabel(TestConfig.SAMPLE_1_MB))
        assertEquals("2 MB", TestConfig.formatSampleSizeLabel(TestConfig.SAMPLE_2_MB))
        assertTrue(TestConfig.maxReadDurationMsForSample(TestConfig.SAMPLE_1_MB) >= 15_000L)

        val baseUrl = server.url("/").toString().trimEnd('/')
        // ~1.1 MB of valid 188-byte MPEG-TS packets
        val largeTs = buildMpegTsBytes(6200)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/live/deep.ts" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "video/mp2t")
                        .setBody(Buffer().write(largeTs))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val result = tester.testM3uAndStream(
            m3uUrl = "$baseUrl/live/deep.ts",
            userAgent = "TiviMate/4.7.0 (Android)",
            targetReadBytes = TestConfig.SAMPLE_1_MB
        )
        assertTrue(result.overallPass)
        assertEquals("MPEG-TS", result.streamFormatDetected)
        assertTrue("Expected >= 1 MB read, got ${result.streamBytesRead}", result.streamBytesRead >= TestConfig.SAMPLE_1_MB)
    }
}
