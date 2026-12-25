# VPN Stream Checker (Android & Google TV)

An open-source Android & Google TV network diagnostic app that automatically switches across WireGuard VPN server locations to test which routes can load and play your M3U/M3U+, HLS (`.m3u8`), or MPEG-TS (`.ts`) stream without HTTP `403` / `511` / `884` / geo-block errors — **with zero Accessibility permissions, zero root, and zero ads**.

- **Download & Full Usage Guide (GitHub Pages):** https://idan-fun.github.io/vpn-stream-checker/
- **Direct APK Download (v1.3.4):** https://idan-fun.github.io/vpn-stream-checker/downloads/vpn-stream-checker-release.apk
- **Privacy Policy:** https://idan-fun.github.io/vpn-stream-checker/privacy-policy.html
- **Buy Me a Tea (Optional Tip via PayPal.Me):** https://paypal.me/IdanDrinksTea

---

## Key Features

- **Multi-Vendor Embedded WireGuard:** Built-in live server catalogs for **Surfshark**, **NordVPN (NordLynx)**, **Mullvad**, and **IVPN**, plus universal `.conf` / `.zip` import for **Proton VPN, Windscribe, AirVPN**, or any custom WireGuard server (with automatic vendor detection and built-in setup guides).
- **Real Media Byte Verification:** Uses HTTP/1.1 (`HttpURLConnection`) with explicit cross-scheme redirects, cookie persistence, `AUTO` media-player User-Agent probing (`TiviMate`, `IPTVSmartersPro`, `Lavf`, `VLC`, etc.), Xtream Codes `player_api.php` connection checks, dummy channel filtering, and `.ts` → `.m3u8` fallback.
- **Latency, Speed & Server Load Graph:** Visual triple-bar chart and side-by-side comparison of startup latency (`ms`), media download speed (`kbps` / `Mbps`), and VPN server load (`%`) across working locations, with configurable sample sizes (`96 KB`, `512 KB`, `1 MB`, `2 MB`), plus automatic collapse of VPN/stream fields, one-tap quick region filters, country flags, and a collapsible live **Global Earth Map** on phones & tablets.
- **Last Worked Category:** Automatically remembers which locations worked per vendor so you can re-test only your working locations with one tap.
- **Dedicated Google TV Dashboard & Phone ↔ TV Sync:** Simplified 10-foot Google TV layout featuring high-contrast luminous D-pad focus highlights, one-click **Get Config from Phone** (PBKDF2 + AES-256-GCM 4-digit PIN Wi-Fi transfer), quick D-pad location filter buttons, a live **Global Earth Map** (highlighting the focused city pin), and a bounded, navigable **Locations, Latency, Speed & Load** card.
- **Privacy-First:** No ads, no analytics trackers, no cloud backend. All keys and URLs stay on your device.

---

## Quick Start

1. Download and install the APK from the [GitHub Pages site](https://idan-fun.github.io/vpn-stream-checker/) or [Releases](https://github.com/idan-fun/vpn-stream-checker/releases).
2. Paste your WireGuard Private Key or tap **Import .conf** on a downloaded `.conf` / `.zip` file (tap **?** in the top bar for per-provider setup steps).
3. Enter your authorized M3U/M3U+ or direct `.m3u8`/`.ts` stream URL.
4. Tap **Start Test** (or **Test Current**) to find and compare working VPN locations.
5. *(Optional)* Tap the **TV ↔ Phone Sync** icon in the top bar to transfer your configuration securely over local Wi-Fi to your Google TV.

---

## Building from Source

```bash
# Run unit tests & build debug APK
gradle testDebugUnitTest assembleDebug --no-daemon
```

For a signed release build (`.aab` + `.apk`), create a local `keystore.properties` file (gitignored) with `storeFile`, `storePassword`, `keyAlias`, and `keyPassword`, then run:

```bash
gradle testReleaseUnitTest bundleRelease assembleRelease --no-daemon
```

---

## Disclaimer

VPN Stream Checker is an independent network diagnostic utility and is not affiliated with, endorsed by, or sponsored by any VPN provider or media service. This repository and app do not include or provide any video streams, playlists, or VPN credentials.
