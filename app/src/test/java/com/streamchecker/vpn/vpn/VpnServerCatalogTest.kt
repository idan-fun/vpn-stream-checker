package com.streamchecker.vpn.vpn

import com.streamchecker.vpn.model.VpnVendor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class VpnServerCatalogTest {

    @Test
    fun parsesSurfsharkNordMullvadAndIvpnCatalogs() {
        val catalog = VpnServerCatalog()

        val surfsharkJson = """
            [
              {"country":"United Kingdom","countryCode":"GB","location":"London","region":"Europe","connectionName":"uk-lon.prod.surfshark.com","pubKey":"SS_LON=","load":40,"type":"generic"},
              {"country":"Germany","countryCode":"DE","location":"Frankfurt","region":"Europe","connectionName":"de-fra.prod.surfshark.com","pubKey":"SS_FRA=","load":12,"type":"generic"}
            ]
        """.trimIndent()
        val ss = catalog.parseSurfsharkJson(surfsharkJson)
        assertEquals(2, ss.size)
        assertEquals("Germany", ss[0].country)
        assertEquals(VpnVendor.SURFSHARK, ss[0].vendor)

        val nordJson = """
            [
              {
                "hostname":"uk765.nordvpn.com","station":"89.35.28.131","load":20,"status":"online",
                "locations":[{"country":{"name":"United Kingdom","code":"GB","city":{"name":"London"}}}],
                "technologies":[{"identifier":"wireguard_udp","metadata":[{"name":"public_key","value":"NORD_KEY_1="}]}]
              },
              {
                "hostname":"uk766.nordvpn.com","station":"89.35.28.132","load":5,"status":"online",
                "locations":[{"country":{"name":"United Kingdom","code":"GB","city":{"name":"London"}}}],
                "technologies":[{"identifier":"wireguard_udp","metadata":[{"name":"public_key","value":"NORD_KEY_2="}]}]
              }
            ]
        """.trimIndent()
        val nord = catalog.parseNordVpnJson(nordJson)
        assertEquals(1, nord.size) // deduplicated to lowest-load server in London
        assertEquals("uk766.nordvpn.com", nord[0].id)
        assertEquals("NORD_KEY_2=", nord[0].pubKey)
        assertEquals("89.35.28.132", nord[0].endpointHost)

        val mullvadJson = """
            [
              {"hostname":"se-sto-wg-001","country_code":"se","country_name":"Sweden","city_name":"Stockholm","fqdn":"se-sto-wg-001.relays.mullvad.net","active":true,"owned":true,"ipv4_addr_in":"185.213.154.1","pubkey":"MULL_KEY="},
              {"hostname":"se-sto-wg-999","country_code":"se","country_name":"Sweden","city_name":"Stockholm","fqdn":"se-sto-wg-999.relays.mullvad.net","active":false,"owned":true,"ipv4_addr_in":"185.213.154.2","pubkey":"INACTIVE="}
            ]
        """.trimIndent()
        val mullvad = catalog.parseMullvadJson(mullvadJson)
        assertEquals(1, mullvad.size)
        assertEquals("Sweden", mullvad[0].country)
        assertEquals("MULL_KEY=", mullvad[0].pubKey)

        val ivpnJson = """
            {
              "wireguard":[
                {
                  "country":"Switzerland","country_code":"CH","city":"Zurich",
                  "hosts":[
                    {"hostname":"ch1.wg.ivpn.net","host":"141.98.252.1","public_key":"IVPN_1=","load":45.0},
                    {"hostname":"ch2.wg.ivpn.net","host":"141.98.252.2","public_key":"IVPN_2=","load":10.5}
                  ]
                }
              ]
            }
        """.trimIndent()
        val ivpn = catalog.parseIvpnJson(ivpnJson)
        assertEquals(1, ivpn.size)
        assertEquals("IVPN_2=", ivpn[0].pubKey)
        assertEquals(2049, ivpn[0].endpointPort)

        // Compact serialization round-trip
        val roundTrip = catalog.deserializeCompactServers(catalog.serializeCompactServers(ivpn), VpnVendor.IVPN)
        assertEquals(ivpn, roundTrip)
    }

    @Test
    fun autoDetectsVendorFromConfAndParsesZipBundles() {
        val fakeKey = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="

        val surfConf = WireGuardConfParser.parseConf(
            """
            [Interface]
            PrivateKey = $fakeKey
            Address = 10.14.0.2/16
            DNS = 162.252.172.57
            [Peer]
            PublicKey = BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=
            Endpoint = nl-ams.prod.surfshark.com:51820
            """.trimIndent(),
            "nl-ams.conf"
        )
        assertNotNull(surfConf)
        assertEquals(VpnVendor.SURFSHARK, surfConf!!.detectedVendor)
        assertEquals(fakeKey, surfConf.privateKey)

        val mullvadConf = WireGuardConfParser.parseConf(
            """
            [Interface]
            PrivateKey = $fakeKey
            Address = 10.66.12.34/32,fc00:bbbb::1/128
            DNS = 10.64.0.1
            [Peer]
            PublicKey = CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC=
            Endpoint = 185.213.154.1:51820
            """.trimIndent(),
            "se-sto-wg-001.conf"
        )
        assertNotNull(mullvadConf)
        assertEquals(VpnVendor.MULLVAD, mullvadConf!!.detectedVendor)
        assertEquals("10.66.12.34/32", mullvadConf.address)

        val ivpnConf = WireGuardConfParser.parseConf(
            """
            [Interface]
            PrivateKey = $fakeKey
            Address = 172.24.10.5/32
            DNS = 172.16.0.1
            [Peer]
            PublicKey = DDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDD=
            Endpoint = ch1.wg.ivpn.net:2049
            """.trimIndent(),
            "ch1.conf"
        )
        assertEquals(VpnVendor.IVPN, ivpnConf!!.detectedVendor)

        // Test ZIP bundle import (e.g., Proton VPN / AirVPN / Windscribe)
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("proton-nl-01.conf"))
            zos.write(
                """
                [Interface]
                PrivateKey = $fakeKey
                Address = 10.2.0.2/32
                DNS = 10.2.0.1
                [Peer]
                PublicKey = EEEEEEEEEEEEEEEEEEEEEEEEEEEEEEEEEEEEEEEEEEE=
                PresharedKey = FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF=
                Endpoint = 185.159.157.1:51820
                """.trimIndent().toByteArray()
            )
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("proton-de-02.conf"))
            zos.write(
                """
                [Interface]
                PrivateKey = $fakeKey
                Address = 10.2.0.2/32
                DNS = 10.2.0.1
                [Peer]
                PublicKey = GGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGG=
                Endpoint = 185.159.157.2:51820
                """.trimIndent().toByteArray()
            )
            zos.closeEntry()
        }

        val zipConfs = WireGuardConfParser.parseZipArchive(ByteArrayInputStream(baos.toByteArray()))
        assertEquals(2, zipConfs.size)
        assertEquals(VpnVendor.CUSTOM, zipConfs[0].detectedVendor)
        val customServer = WireGuardConfParser.toCustomVpnServer(zipConfs[1])
        assertNotNull(customServer)
        assertEquals("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF=", customServer!!.presharedKey)
        assertTrue(WireGuardConfParser.isRawPrivateKey(fakeKey))
    }
}
