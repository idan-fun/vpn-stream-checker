---
name: release-and-publish
description: >-
  Use this skill whenever building a new release of VPN Stream Checker to run unit tests,
  generate and verify the signed Play Store AAB and APK, update the GitHub Pages download
  site and SHA-256, audit for secrets, push to GitHub, tag a release, and verify live Pages.
---

# Release & Publish VPN Stream Checker

Follow these steps in order whenever cutting a new version of `VPN Stream Checker`.

## 1. Bump Version
1. Increment `versionCode` (+1) and `versionName` (`1.2.x`) in `app/build.gradle.kts`.
2. Update the version string in `play-store-release/PLAY_STORE_LISTING.md`.

## 2. Test, Build & Verify Release Artifacts
1. Run the full release test and build pipeline:
   ```bash
   gradle testReleaseUnitTest bundleRelease assembleRelease --no-daemon
   ```
2. Confirm all unit tests pass (`app/build/test-results/testReleaseUnitTest/TEST-*.xml`), `lintVitalRelease` passes cleanly, and zero compiler errors occur.
3. Copy signed outputs to `play-store-release/` and verify bundle signature:
   ```bash
   cp app/build/outputs/bundle/release/app-release.aab play-store-release/vpn-stream-checker-release.aab
   cp app/build/outputs/apk/release/app-release.apk play-store-release/vpn-stream-checker-release.apk
   jarsigner -verify play-store-release/vpn-stream-checker-release.aab | head -n 5
   ```

## 3. Update GitHub Pages Download & Docs
1. Copy the newly signed APK into the GitHub Pages downloads folder and compute its SHA-256:
   ```bash
   mkdir -p docs/downloads
   cp play-store-release/vpn-stream-checker-release.apk docs/downloads/vpn-stream-checker-release.apk
   sha256sum docs/downloads/vpn-stream-checker-release.apk
   ```
2. Update the version label (`v1.2.x`) and SHA-256 hash in `docs/index.html` and `README.md`.

## 4. Mandatory Secret Audit Before Commit
1. Stage intended changes (force-adding only the public release APK):
   ```bash
   git add -A
   git add -f docs/downloads/vpn-stream-checker-release.apk
   ```
2. Inspect `git diff --cached --name-only` and verify **none** of the following are staged:
   - `keystore.properties`, `*.jks`, `*.keystore`, `local.properties`, `*.conf`, `*.aab`, `.env`, `admob.properties`
3. Scan the staged diff for hardcoded passwords, real WireGuard private keys, or personal stream URLs before committing.

## 5. Commit, Push, Tag Release & Verify Pages
1. Ensure noreply git author identity is configured (`idan-fun` / `idan-fun@users.noreply.github.com`), then commit and push `main`:
   ```bash
   git commit -m "Release v<VERSION>: <short summary>"
   git push origin main
   ```
2. Create the GitHub Release pointing to the GitHub Pages APK URL (do not upload binary assets to `uploads.github.com` from the sandbox VM, as that host is not credential-proxied):
   ```bash
   gh release create v<VERSION> --repo idan-fun/vpn-stream-checker \
     --title "VPN Stream Checker v<VERSION> (Android & Google TV)" \
     --notes "Direct APK Download: https://idan-fun.github.io/vpn-stream-checker/downloads/vpn-stream-checker-release.apk (SHA-256: <SHA256>)"
   ```
3. Watch the latest `pages-build-deployment` run via `gh run list --repo idan-fun/vpn-stream-checker --limit 3` and verify `HTTP/2 200` on:
   - `https://idan-fun.github.io/vpn-stream-checker/`
   - `https://idan-fun.github.io/vpn-stream-checker/downloads/vpn-stream-checker-release.apk`
   - `https://idan-fun.github.io/vpn-stream-checker/privacy-policy.html`
