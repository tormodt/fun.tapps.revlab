# Store Setup & Blog Draft (`fun.tapps.revlab`)

## Public URLs (for Play Console & App Store Connect)

- **Web App:** https://revlab.tapps.fun/
- **Architecture & Credits:** https://revlab.tapps.fun/info.html
- **Privacy Policy:** https://revlab.tapps.fun/privacy.html
- **Card Banner (`tapps.fun` 1024×500):** https://revlab.tapps.fun/feature.png
- **OG Preview (`1200×630`):** https://revlab.tapps.fun/preview-camaro.jpg
- **Support:** https://github.com/tormodt/fun.tapps.revlab/issues

## Google Play Console (Closed Alpha — Phone/Tablet + Automotive)

1. Create app in Play Console with package ID **`fun.tapps.revlab`** (enable **Google Play App Signing**).
2. Complete required store declarations:
   - Privacy policy URL: `https://revlab.tapps.fun/privacy.html`
   - Data safety: no data collected, no data shared (optional location/car speed stays on-device).
   - App access / ads / content rating: free, no login, no ads.
3. Add **Form factors → Android Automotive OS** if publishing the automotive track.
4. Upload your first `.aab` manually once per track (or configure service account with Release permissions in Play Console → API access).
   - Note: `dev-sideload.keystore` is only for local/GitHub sideloading. Play Console requires your **shared Upload Keystore**.
5. Add these **GitHub Secrets** in `tormodt/fun.tapps.revlab` → Settings → Secrets and variables → Actions:
   - `ANDROID_KEYSTORE_BASE64` (base64 of your shared upload keystore)
   - `ANDROID_KEYSTORE_PASSWORD`
   - `ANDROID_KEY_ALIAS`
   - `ANDROID_KEY_PASSWORD`
   - `GOOGLE_PLAY_SERVICE_ACCOUNT_JSON`

## Apple App Store Connect & TestFlight (iOS / iPadOS)

1. In Apple Developer Portal, register App ID **`fun.tapps.revlab`** and create:
   - An **Apple Distribution** certificate (export as `.p12`).
   - An **App Store** provisioning profile for `fun.tapps.revlab`.
2. In App Store Connect, create the app (**Rev Lab**, Bundle ID `fun.tapps.revlab`), and create an **App Store Connect API key** (`.p8`, Key ID, Issuer ID).
   - Privacy policy URL: `https://revlab.tapps.fun/privacy.html`
   - Support URL: `https://revlab.tapps.fun/info.html`
3. Add these **GitHub Secrets** in `tormodt/fun.tapps.revlab`:
   - `APPLE_CERT_P12_BASE64`
   - `APPLE_CERT_PASSWORD`
   - `APPLE_PROVISIONING_PROFILE_BASE64`
   - `APPLE_TEAM_ID`
   - `APP_STORE_CONNECT_API_KEY_ID`
   - `APP_STORE_CONNECT_ISSUER_ID`
   - `APP_STORE_CONNECT_API_KEY_P8`

## Blog Draft for `tapps.fun` (Norwegian)

```markdown
---
title: "Rev Lab — motorsimulator i nettleseren, på mobil og i bilen"
date: 2026-12-27
slug: revlab-multiplattform
image: "https://revlab.tapps.fun/preview-camaro.jpg"
---

![Svart 2010 Camaro RS/SS med ground effect](https://revlab.tapps.fun/preview-camaro.jpg)

Jeg har laget **Rev Lab** — en multiplattform-port av den fysikkbaserte motorsimulatoren **Firing Order** (opprinnelig laget av [Meenic](https://github.com/Meenic/firing-order) under MIT-lisens) til nettleser, Android, Android Automotive OS og iOS/iPadOS — med selve C++-kjernen helt urørt.

Ingen lydsamples, ingen tredjeparts lydbiblioteker: hver eneste motor (25 totalt, fra Muscle V8 og 1.9 TDI til Grand Prix V10 og Cosworth GMA V12) simuleres 96 000 ganger i sekundet i sanntid.

- **Prøv rett i nettleseren (WebAssembly + AudioWorklet):** [revlab.tapps.fun](https://revlab.tapps.fun/)
- **Slik fungerer det på hver plattform:** [revlab.tapps.fun/info.html](https://revlab.tapps.fun/info.html)
- **Android & Android Automotive OS (APK/AAB):** [GitHub Releases](https://github.com/tormodt/fun.tapps.revlab/releases/tag/android-v0.2.0)
- **Kildekode:** [tormodt/fun.tapps.revlab](https://github.com/tormodt/fun.tapps.revlab)

### Hva som er bygget
- **Web (WASM):** ES6 WebAssembly i `AudioWorklet` med `HQ 96k / ECO 48k`-bryter, lineær resampling og multi-touch-pedaler.
- **Android (telefon & nettbrett):** Kotlin + Jetpack Compose, NDK + AAudio med egen høyprioritets render-tråd (`ADPF`) og 83 ms lock-free FIFO for jevn lyd på mobil.
- **Android Automotive OS:** Egen `automotive`-build med `MediaBrowserService` for rattkontroller og **Car Speed**-modus (`CarPropertyManager` + GPS-fallback) så motoren følger bilens faktiske fart.
- **iOS & iPadOS:** SwiftUI + UIKit multi-touch-pedaler koblet til AudioToolbox `RemoteIO`.

Stor takk og cred til [Meenic/firing-order](https://github.com/Meenic/firing-order) for den geniale simulatoren!
```
