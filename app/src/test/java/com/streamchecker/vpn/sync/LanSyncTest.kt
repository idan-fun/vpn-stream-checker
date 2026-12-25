package com.streamchecker.vpn.sync

import com.streamchecker.vpn.model.TestConfig
import com.streamchecker.vpn.model.VpnVendor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException

class LanSyncTest {

    @Test
    fun syncCryptoRoundTripAndWrongPinRejection() {
        val pin = SyncCrypto.generatePin()
        assertEquals(4, pin.length)
        assertTrue(pin.all { it.isDigit() })

        val salt = SyncCrypto.generateSalt()
        val secret = """{"key":"super-secret-wireguard-key","url":"https://example.com/live.m3u"}"""

        val env = SyncCrypto.encrypt(secret, pin, salt)
        assertNotEquals(secret, env.ciphertextBase64)

        val decrypted = SyncCrypto.decrypt(env, pin, salt)
        assertEquals(secret, decrypted)

        val wrongPin = if (pin == "0000") "9999" else "0000"
        var failed = false
        try {
            SyncCrypto.decrypt(env, wrongPin, salt)
        } catch (_: GeneralSecurityException) {
            failed = true
        }
        assertTrue("Expected decryption to fail with wrong PIN", failed)
    }

    @Test
    fun syncPayloadJsonRoundTripPreservesAllVendorAndStreamSettings() {
        val original = SyncPayload(
            sourceDevice = "Pixel 9",
            selectedVendor = VpnVendor.MULLVAD,
            vendors = mapOf(
                VpnVendor.SURFSHARK to SyncVendorConfig(
                    privateKey = "SURF_KEY_BASE64",
                    selectAllLocations = false,
                    selectedServerIds = listOf("de-fra", "nl-ams"),
                    lastWorkedServerIds = listOf("de-fra", "il-tlv")
                ),
                VpnVendor.MULLVAD to SyncVendorConfig(
                    privateKey = "MULLVAD_KEY_BASE64",
                    interfaceAddress = "10.66.1.2/32",
                    interfaceDns = "10.64.0.1",
                    selectAllLocations = true,
                    lastWorkedServerIds = listOf("se-sto-wg-001")
                )
            ),
            customServersJson = """[{"id":"proton-nl","country":"Netherlands"}]""",
            m3uUrl = "https://example.com/get.php?u=a&p=b",
            userAgent = "TiviMate/4.7.0 (Android)",
            channelFilter = "Sport",
            stopOnFirstWorking = false,
            streamSampleBytes = TestConfig.SAMPLE_1_MB
        )

        val decoded = SyncPayload.fromJson(original.toJson())
        assertEquals(original.sourceDevice, decoded.sourceDevice)
        assertEquals(VpnVendor.MULLVAD, decoded.selectedVendor)
        assertEquals("SURF_KEY_BASE64", decoded.vendors[VpnVendor.SURFSHARK]?.privateKey)
        assertEquals(listOf("de-fra", "il-tlv"), decoded.vendors[VpnVendor.SURFSHARK]?.lastWorkedServerIds)
        assertEquals("10.66.1.2/32", decoded.vendors[VpnVendor.MULLVAD]?.interfaceAddress)
        assertEquals(original.customServersJson, decoded.customServersJson)
        assertEquals(original.m3uUrl, decoded.m3uUrl)
        assertEquals(original.userAgent, decoded.userAgent)
        assertEquals("Sport", decoded.channelFilter)
        assertEquals(TestConfig.SAMPLE_1_MB, decoded.streamSampleBytes)
        assertTrue(decoded.summaryLine().contains("Mullvad"))
        assertTrue(decoded.summaryLine().contains("Key ✓"))
        assertTrue(decoded.summaryLine().contains("Stream URL ✓"))
    }

    @Test
    fun parseTargetAddressSupportsFullIpPortBareIpAndLastOctetShorthand() {
        assertEquals(
            TargetEndpoint("192.168.1.42", 8765),
            LanSyncManager.parseTargetAddress("192.168.1.42:8765", "192.168.1.10")
        )
        assertEquals(
            TargetEndpoint("192.168.1.42", LanSyncManager.DEFAULT_PORT),
            LanSyncManager.parseTargetAddress("http://192.168.1.42/", "192.168.1.10")
        )
        assertEquals(
            TargetEndpoint("192.168.1.42", LanSyncManager.DEFAULT_PORT),
            LanSyncManager.parseTargetAddress("42", "192.168.1.10")
        )
        assertEquals(
            TargetEndpoint("192.168.1.42", 9001),
            LanSyncManager.parseTargetAddress(".42:9001", "192.168.1.10")
        )
        assertNull(LanSyncManager.parseTargetAddress("", "192.168.1.10"))
        assertNull(LanSyncManager.parseTargetAddress("192.168.1.42:99999", "192.168.1.10"))
    }

    @Test
    fun endToEndLocalhostSyncRejectsWrongPinThenTransfersEncryptedPayload() = runBlocking {
        val receivedDeferred = CompletableDeferred<SyncPayload>()
        val session = LanSyncManager.startReceiver(
            scope = this,
            deviceName = "Google TV Test",
            bindPort = 0,
            broadcastUdp = false,
            onReceived = { payload -> receivedDeferred.complete(payload) },
            onStatusError = { }
        )

        try {
            val payload = SyncPayload(
                sourceDevice = "Test Phone",
                selectedVendor = VpnVendor.SURFSHARK,
                vendors = mapOf(
                    VpnVendor.SURFSHARK to SyncVendorConfig(
                        privateKey = "TEST_PRIVATE_KEY_44_CHARS_BASE64",
                        lastWorkedServerIds = listOf("de-fra", "ch-zur")
                    )
                ),
                m3uUrl = "https://stream.example.org/playlist.m3u",
                streamSampleBytes = TestConfig.SAMPLE_512_KB
            )

            // 1. Wrong PIN must be rejected cleanly with HTTP 403
            val wrongPin = if (session.pin == "1234") "5678" else "1234"
            val badResult = LanSyncManager.sendToReceiver(
                host = "127.0.0.1",
                port = session.port,
                pin = wrongPin,
                payload = payload
            )
            assertTrue("Expected wrong PIN to fail", badResult.isFailure)
            assertTrue(badResult.exceptionOrNull()?.message.orEmpty().contains("Wrong PIN"))

            // 2. Correct PIN fetches /info salt, encrypts, and transfers payload
            val goodResult = LanSyncManager.sendToReceiver(
                host = "127.0.0.1",
                port = session.port,
                pin = session.pin,
                payload = payload
            )
            assertTrue("Expected sync to succeed: ${goodResult.exceptionOrNull()}", goodResult.isSuccess)

            val received = withTimeout(5_000L) { receivedDeferred.await() }
            assertEquals("Test Phone", received.sourceDevice)
            assertEquals("https://stream.example.org/playlist.m3u", received.m3uUrl)
            assertEquals("TEST_PRIVATE_KEY_44_CHARS_BASE64", received.vendors[VpnVendor.SURFSHARK]?.privateKey)
            assertEquals(listOf("de-fra", "ch-zur"), received.vendors[VpnVendor.SURFSHARK]?.lastWorkedServerIds)
            assertEquals(TestConfig.SAMPLE_512_KB, received.streamSampleBytes)
        } finally {
            session.close()
        }
    }
}
