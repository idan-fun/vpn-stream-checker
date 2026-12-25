# VPN Stream Checker (Android & Google TV)

An open-source Android & Google TV network diagnostic app that automatically switches across WireGuard VPN server locations to test which routes can load and play your M3U/M3U+, HLS (`.m3u8`), or MPEG-TS (`.ts`) stream without HTTP `403` / `511` / `884` / geo-block errors — **with zero Accessibility permissions, zero root, and zero ads**.

- **Download & Full Usage Guide (GitHub Pages):** https://idan-fun.github.io/vpn-stream-checker/
- **Direct APK Download (v1.3.10):** https://idan-fun.github.io/vpn-stream-checker/downloads/vpn-stream-checker-release.apk
- **Privacy Policy:** https://idan-fun.github.io/vpn-stream-checker/privacy-policy.html
- **Buy Me a Tea (Optional Tip via PayPal.Me):** https://paypal.me/IdanDrinksTea

---

## Key Features

- **Multi-Vendor Embedded WireGuard:** Built-in live server catalogs for **Surfshark**, **NordVPN (NordLynx)**, **Mullvad**, and **IVPN**, plus universal `.conf` / `.zip` import for **Proton VPN, Windscribe, AirVPN**, or any custom WireGuard server (with automatic vendor detection and built-in setup guides).
- **Smart & Fast Media Verification:** Prioritizes **Last Worked** and nearby low-load servers first (toggleable in Settings), shows live **ETA remaining** with **Pause / Resume** mid-scan, and verifies real MPEG-TS / HLS video bytes (`TiviMate`, `IPTVSmartersPro`, `Lavf`, `VLC` User-Agents, Xtream active connection checks, `.ts` → `.m3u8` fallback).
- **Best Overall Ranking, Quality Badges & Triple-Bar Graphs:** Ranks working locations by composite **Best Overall** score (or Latency, Speed, Load), labels each working route with `4K` / `FHD` / `HD` / `SD` bitrate readiness badges, and plots Latency (`ms`), Speed (`Mbps`), and Server Load (`%`) side-by-side.
- **Last Worked & One-Tap Quick Filters:** Automatically remembers working locations per vendor and lets you switch regions or re-test proven servers with one tap on both TV and Phone.
- **Dedicated Google TV Dashboard & Phone ↔ TV Sync:** 10-foot Google TV layout with luminous D-pad focus highlights, 4-digit PIN AES-256-GCM Wi-Fi sync, live **Global Earth Map** (also available as a collapsible card on Phone), and a bounded 2-per-row navigable **Locations & Metrics** card.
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
