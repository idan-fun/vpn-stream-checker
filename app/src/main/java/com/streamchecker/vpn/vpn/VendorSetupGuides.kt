package com.streamchecker.vpn.vpn

import com.streamchecker.vpn.model.VpnVendor

data class VendorGuide(
    val title: String,
    val url: String,
    val steps: String
)

object VendorSetupGuides {

    fun guideFor(vendor: VpnVendor): VendorGuide = when (vendor) {
        VpnVendor.SURFSHARK -> VendorGuide(
            title = "Surfshark — Get WireGuard Key or .conf",
            url = vendor.setupUrl,
            steps = """
                1. Log in at my.surfshark.com → VPN → Manual setup → WireGuard.
                2. Tap "I don't have a key pair" → Name it → Generate a new key pair.
                3. Copy the Private Key and paste it here (OR download any single location .conf file and tap "Import .conf / .zip").

                Auto-loads all ~140+ live Surfshark locations automatically with your single key!
            """.trimIndent()
        )

        VpnVendor.NORDVPN -> VendorGuide(
            title = "NordVPN (NordLynx) — Get WireGuard Key",
            url = vendor.setupUrl,
            steps = """
                1. Log in at my.nordaccount.com → Services → NordVPN → Manual setup → Access token → Generate new token.
                2. Retrieve your NordLynx Private Key using that token:
                   curl -u token:YOUR_TOKEN https://api.nordvpn.com/v1/users/services/credentials
                3. Copy the "nordlynx_private_key" value from the JSON response and paste it here (or import a NordLynx .conf file).

                Auto-loads live NordVPN NordLynx cities worldwide with your single key!
            """.trimIndent()
        )

        VpnVendor.MULLVAD -> VendorGuide(
            title = "Mullvad — Import Any Single .conf File",
            url = vendor.setupUrl,
            steps = """
                1. Log in at mullvad.net/en/account/wireguard-config.
                2. Generate a WireGuard key pair (if you don't have one) and pick ANY single server location.
                3. Download that single .conf file and tap "Import .conf / .zip" here.

                Why import .conf? Mullvad assigns a unique Interface IP (e.g., 10.66.x.y/32) per key. Importing 1 file automatically detects Mullvad, saves your Private Key + IP Address, and loads all ~90+ live Mullvad cities!
            """.trimIndent()
        )

        VpnVendor.IVPN -> VendorGuide(
            title = "IVPN — Import Any Single .conf File",
            url = vendor.setupUrl,
            steps = """
                1. Log in at ivpn.net/account → WireGuard Config Generator.
                2. Generate a key pair and download ANY single location .conf file.
                3. Tap "Import .conf / .zip" here and select that file.

                Importing 1 file automatically detects IVPN, saves your Private Key + assigned 172.x.x.x IP Address, and loads all ~58 live IVPN cities!
            """.trimIndent()
        )

        VpnVendor.CUSTOM -> VendorGuide(
            title = "Proton VPN, Windscribe, AirVPN & Custom WireGuard",
            url = vendor.setupUrl,
            steps = """
                Import one or multiple .conf files — or a .zip bundle of .conf files — from ANY WireGuard VPN provider:

                • Proton VPN: account.protonvpn.com → Downloads → WireGuard configuration → select Android/Linux → download configs for the countries you want to test → Import them here.
                • Windscribe: windscribe.com/getconfig/wireguard → select locations → download .conf files → Import here.
                • AirVPN: airvpn.org/generator → choose WireGuard → select multiple countries/servers → Download .zip → Import the .zip directly!
                • Private Internet Access / Self-Hosted / Other: export your WireGuard .conf file(s) and tap "Import .conf / .zip".

                Tip: In the Android file picker, long-press to select multiple .conf files at once, or pick a .zip archive containing all of them.
            """.trimIndent()
        )
    }

    fun allVendorsOverview(): String = buildString {
        VpnVendor.entries.forEachIndexed { idx, v ->
            val g = guideFor(v)
            appendLine("━━ ${g.title} ━━")
            appendLine(g.steps)
            if (idx < VpnVendor.entries.lastIndex) appendLine()
        }
    }
}
