# Store Setup & Blog Draft (`fun.tapps.revlab`)

## Public URLs (for Play Console & App Store Connect)

- **Web App:** https://revlab.tapps.fun/
- **Guide & Overview:** https://tapps.fun/games/revlab/
- **Architecture & Credits:** https://revlab.tapps.fun/info.html
- **Privacy Policy:** https://revlab.tapps.fun/privacy.html
- **Support:** https://tapps.fun/contact.html
- **Feature Banner (`1024×500`):** https://tapps.fun/assets/games/revlab/feature.png

## Google Play Console (Mobile + Android Automotive OS)

Metadata, official `data-safety.csv` (zero data collected/shared), release notes, and opaque RGB store graphics live in `android/app/src/main/play/`.

### One-time Console Setup
1. Create app in Play Console with package ID **`fun.tapps.revlab`** (enable **Google Play App Signing**).
2. Complete store declarations:
   - Privacy policy URL: `https://revlab.tapps.fun/privacy.html`
   - Data safety: import `android/app/src/main/play/data-safety.csv` (no data collected, no data shared; optional location/car speed stays on-device).
   - App access / ads / content rating: free, no login, no ads.
3. Optional: add **Form factors → Android Automotive OS** to enable the `automotive:internal` track.
4. Upload the **first** `.aab` manually once per track (Play Console requires the initial upload before API publishing works).
   - `dev-sideload.keystore` is strictly for local/GitHub sideloading. Play Console requires your **shared Upload Keystore**.

### Option A: Local Gradle Play Publisher (Windows)
Place your shared `keystore.properties` and `play-service-account.json` either in `android/` or two directories up (`..\..\`, shared across `fun.tapps.*` repos; both are gitignored):
- `android\publish-metadata.cmd` — uploads listings, contact info, and store graphics (`publishMobileReleaseListing`).
- `android\publish-release.cmd` — builds & uploads Mobile AAB (`publishMobileReleaseBundle`).
- `android\publish-release.cmd automotive` — builds & uploads Automotive AAB (`publishAutomotiveReleaseBundle`).

### Option B: GitHub Actions (`android-release.yml`)
Add these **GitHub Secrets** in `tormodt/fun.tapps.revlab` → Settings → Secrets and variables → Actions, then push an `android-v*` tag:
- `ANDROID_KEYSTORE_BASE64` (base64 of your shared upload keystore)
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`
- `GOOGLE_PLAY_SERVICE_ACCOUNT_JSON`

The workflow uploads Mobile to `alpha` (`draft`) and attempts Automotive to `automotive:internal` (`draft`, `continue-on-error: true` until Automotive is enabled in Play Console).

## Apple App Store Connect & TestFlight (iOS / iPadOS)

Metadata (`en-US`, `no`), screenshots (`1290×2796` iPhone 6.7", `2048×2732` iPad Pro 12.9"), `ios/scripts/sync_asc_metadata.py`, and `codemagic.yaml` are all ready in the repo.

### One-time Console Setup
1. In Apple Developer Portal, register App ID **`fun.tapps.revlab`** and create an **App Store** provisioning profile (`revlab_app_store`) using your `tapps_dist` distribution certificate.
2. In App Store Connect, create the app (**Rev Lab**, Bundle ID `fun.tapps.revlab`).
   - Category: **Entertainment**
   - Privacy policy URL: `https://revlab.tapps.fun/privacy.html`
   - Support URL: `https://tapps.fun/contact.html`
   - Marketing URL: `https://revlab.tapps.fun/`

### Option A: Codemagic (`codemagic.yaml`) — Matches Other `fun.tapps.*` Apps
1. Connect `tormodt/fun.tapps.revlab` in Codemagic with existing integration `tapps_asc`, certificate `tapps_dist`, and profile `revlab_app_store`.
2. Optional: paste the numeric Apple App ID into `APP_STORE_APPLE_ID` in `codemagic.yaml` to auto-fetch the latest TestFlight build number.
3. Push an `ios-v*` tag to trigger `ios-release` (builds & signs `RevLab.ipa`).
4. Run `ios-sync-metadata` manually once to sync App Store Connect metadata, URLs, TestFlight feedback email, and screenshots.

### Option B: GitHub Actions (`ios-release.yml`)
Add these **GitHub Secrets** in `tormodt/fun.tapps.revlab` and push an `ios-v*` tag:
- `APPLE_CERT_P12_BASE64`
- `APPLE_CERT_PASSWORD`
- `APPLE_PROVISIONING_PROFILE_BASE64`
- `APPLE_TEAM_ID`
- `APP_STORE_CONNECT_API_KEY_ID`
- `APP_STORE_CONNECT_ISSUER_ID`
- `APP_STORE_CONNECT_API_KEY_P8`

---

## Blog Draft for `tapps.fun` (Published at `/blog/rev-lab-96khz-wasm-engine-audio.html`)

Live article: https://tapps.fun/blog/rev-lab-96khz-wasm-engine-audio.html
