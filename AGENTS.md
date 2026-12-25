---
description: Core security, release, UI, and Play Store guardrails for VPN Stream Checker (Android & Google TV).
---

# VPN Stream Checker — Project Rules

## Security & Secret Hygiene (Strict)
- Never commit or hardcode real WireGuard private keys, personal IPTV/M3U stream URLs or credentials, `keystore.properties`, `*.jks`, `local.properties`, `*.conf`, or personal email addresses in code, docs, tests, or git history.
- Keep `keystore.properties`, `*.jks`, `*.aab`, `*.apk` (except the explicitly force-added public release APK at `docs/downloads/vpn-stream-checker-release.apk`), `*.conf`, and `local.properties` excluded via `.gitignore`.
- Use GitHub noreply commit metadata (`idan-fun@users.noreply.github.com`) and audit `git diff --cached` before every push.

## Automatic GitHub & GitHub Pages Updates
- After every release build of this app, automatically run the `release-and-publish` skill to update `docs/downloads/vpn-stream-checker-release.apk`, refresh the version and SHA-256 on GitHub Pages (`docs/index.html`, `README.md`), run the pre-commit secret audit, commit and push to `idan-fun/vpn-stream-checker`, tag a GitHub Release, and verify the live Pages deployment.

## UI & Cross-Device Invariants (Phone + Google TV)
- All dialogs must use `MainActivity.themedDialog(title, iconRes)` (`MaterialAlertDialogBuilder` with `dialog_header_bar.xml` and `ThemeOverlay.SurfsharkStreamTester.AlertDialog`) so every header dialog shares the same dark Material 3 styling and vertically centered title inside the header stripe. Never introduce legacy `AlertDialog.Builder` calls.
- Prevent horizontal clipping on narrow phones (360dp width): use balanced `MaterialButtonToggleGroup` or `HorizontalScrollView` for multi-option controls.
- Maintain Google TV compatibility: keep `LEANBACK_LAUNCHER`, `tv_banner`, `touchscreen`/`leanback` `required="false"`, visible D-pad focus highlights (`?attr/selectableItemBackground`), and `ActivityNotFoundException` fallbacks around file picker and browser intents.

## Architecture, Build & Play Store Constraints
- Never reintroduce Accessibility permissions, Watch Mode, or AdMob/ad SDKs.
- Monetization uses Google Play Billing Library 9+ (`com.android.billingclient:billing` Java artifact — avoid `-ktx` while on Kotlin 1.9.x) for optional consumable tips only (`tip_coffee_small`, `tip_coffee_medium`, `tip_coffee_large`), with zero locked features.
- Keep `compileSdk = 36`, `targetSdk = 36`, 16 KB aligned WireGuard native libs, and Google's Maven Central mirror (`https://maven-central.storage-download.googleapis.com/maven2/`) ahead of `mavenCentral()` in `settings.gradle.kts` to prevent HTTP 429 build failures.
