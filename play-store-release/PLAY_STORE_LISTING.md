# Google Play Store Submission Kit — VPN Stream Checker

## 1. Release Files Ready to Upload
- **Signed Android App Bundle (upload this to Play Console):** `play-store-release/vpn-stream-checker-release.aab`
- **Signed Release APK (for direct device testing):** `play-store-release/vpn-stream-checker-release.apk`
- **Upload Keystore (KEEP SAFE & BACKED UP — never lose this!):** `play-store-release/upload-keystore.jks`
- **Keystore Credentials (keep private):** `keystore.properties`
- **High-Res App Icon (`512×512` PNG):** `play-store-release/store-assets/icon-512x512.png`
- **Feature Graphic (`1024×500` PNG):** `play-store-release/store-assets/feature-graphic-1024x500.png`
- **Privacy Policy HTML (host on GitHub Pages / your site):** `play-store-release/privacy-policy.html`

> **CRITICAL:** Back up `play-store-release/upload-keystore.jks` and `keystore.properties` to a secure password manager or private drive. You need this upload key for all future Play Store updates. Also replace `[REPLACE_WITH_YOUR_SUPPORT_EMAIL]` inside `privacy-policy.html` before hosting it.

---

## 2. Store Listing Copy (Copy & Paste into Play Console)

- **App Name (max 30 chars):** `VPN Stream Checker`
- **Package Name (`applicationId`):** `com.streamchecker.vpn`
- **Category:** `Tools`
- **Short Description (max 80 chars):**
  `Test your M3U, HLS & MPEG-TS stream URLs across WireGuard VPN server locations.`
- **Full Description:**
  ```text
  VPN Stream Checker is a fast network diagnostic tool that helps you test whether your own M3U, HLS (.m3u8), or MPEG-TS (.ts) stream URLs connect cleanly across global WireGuard VPN server locations.

  KEY FEATURES
  • Multi-Vendor WireGuard Support: Built-in live server lists for Surfshark, NordVPN (NordLynx), Mullvad, and IVPN — plus universal .conf and .zip import for Proton VPN, Windscribe, AirVPN, or any custom WireGuard server.
  • Automatic Vendor Detection: Import any WireGuard .conf file or .zip bundle and the app automatically detects the VPN provider, extracts your credentials, and loads the matching live locations list.
  • Built-In Setup Guides: Step-by-step instructions right inside the app showing how to retrieve a WireGuard key or .conf file from each supported provider.
  • Real Media Byte Verification: Checks HTTP status codes, redirects, time-to-first-byte (TTFB), throughput (kbps), and MPEG-TS / HLS stream integrity rather than just basic pings.
  • Smart HTTP Diagnostics: Detects HTTP 403, 429, 511, and 884 blocks, supports automatic or custom media-player User-Agents, and displays full per-location HTTP traces.
  • Always-Updated Location Picker: Browse, search, filter by region, or test all available server locations by default, then filter and sort to see the fastest working routes first.
  • Privacy-First: Zero ads, zero analytics trackers, zero Accessibility permissions, and zero cloud collection. Your URLs and WireGuard keys stay strictly on your device.

  IMPORTANT NOTICE
  VPN Stream Checker is an independent network diagnostic utility. It is not affiliated with, endorsed by, or sponsored by any VPN provider (including Surfshark, NordVPN, Mullvad, IVPN, Proton, Windscribe, or AirVPN) or media service. This app does not provide, host, or include any playlists, channels, or media content — users must supply their own authorized stream URLs.
  ```

---

## 3. Mandatory Play Console Policy Declarations

### A. VpnService Policy Declaration (App Content → VpnService)
Google Play requires a declaration because the app uses Android's `VpnService` (via WireGuard):
- **Core functionality explanation:**
  > VPN Stream Checker is a VPN route and media-stream connectivity diagnostic utility. Using Android's `VpnService` via the open-source WireGuard protocol is core to the app's primary purpose: connecting on demand to user-selected WireGuard VPN server endpoints so the user can measure stream reachability, latency (TTFB), and media throughput across different server locations.
- **Data handling & encryption:**
  > All traffic routed through the VPN tunnel is encrypted using WireGuard directly between the user's device and the user-configured WireGuard endpoint. The app does not collect, log, sell, or monetize user traffic, nor does it show ads or manipulate traffic for other apps.

### B. Foreground Service Permission Declaration (`FOREGROUND_SERVICE_DATA_SYNC`)
- **Justification:**
  > Runs a user-initiated network diagnostic sweep across selected VPN locations while displaying an ongoing progress notification with a one-tap Stop button.
- **Demo video:** Record a quick 15-second screen recording on your phone showing tapping **Auto-Test**, seeing the progress notification in the status bar, and tapping **Stop**.

### C. Data Safety Form (App Content → Data Safety)
- **Does your app collect or share any of the required user data types?** → **No**
  *(All preferences, stream URLs, and WireGuard keys remain stored strictly on-device in private SharedPreferences with `allowBackup=false`; no developer servers, billing SDKs, or analytics SDKs exist.)*

### D. Optional Peer-to-Peer Tip Link (PayPal.Me)
The app includes a completely optional **"Buy Me a Tea"** dialog linking externally to `https://paypal.me/IdanDrinksTea` (with `$3`, `$5`, `$10`, and custom amount shortcuts, plus a Copy Link button for Google TV):
- **Zero locked features or digital perks:** 100% of app features are free and unlocked for every user.
- **No Play Billing products needed:** The `com.android.vending.BILLING` permission and Google Play Billing SDK have been removed, so no Play Console in-app product setup is required.
- **Review note:** If Google Play reviewers ask about the external link, confirm that it is a purely voluntary peer-to-peer tip ("Buy Me a Tea") that unlocks no in-app content, features, or subscriptions and is not labeled as a charitable donation.

### E. Screenshots Required (Phone)
Take **at least 2 screenshots** on your Android phone (portrait `16:9` or `9:16`, PNG/JPG) showing:
1. The main screen with the Live Locations card & controls.
2. Test Results showing working locations + HTTP Trace / speed metrics.
*(Tip: mask or use a placeholder URL like `https://example.com/playlist.m3u` in screenshots so you don't expose your personal credentials on the public Play Store!)*

---

## 4. Step-by-Step Play Console Publishing Checklist
1. Sign in to **Google Play Console** (`https://play.google.com/console`) with your Developer account.
2. Host `privacy-policy.html` (e.g., on GitHub Pages) and copy its public HTTPS URL.
3. Click **Create app** → Name: `VPN Stream Checker`, Free, App, accept Developer Program Policies.
4. Complete all items under **App content**:
   - Privacy Policy URL
   - App Access (all functionality available without special login; note reviewers can test "Test Current" with any public `.m3u8` test stream such as `https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8`)
   - Ads → **No, my app does not contain ads**
   - Content Rating → IARC questionnaire (Tools / Utility → Everyone)
   - Target Audience → 18+ (simplest compliance; not designed for children)
   - Data Safety → No data collected or shared by the app
   - VpnService & Foreground Service declarations (use text above)
5. Complete **Main store listing** with the copy above, `icon-512x512.png`, `feature-graphic-1024x500.png`, and 2+ phone screenshots.
6. Upload `play-store-release/vpn-stream-checker-release.aab` (version `1.2.10`, `versionCode 13`) to **Internal testing** or **Closed testing** (14 days with 12+ testers on new personal accounts; organization accounts can publish straight to **Production**), enable **Play App Signing**, and submit for review.
