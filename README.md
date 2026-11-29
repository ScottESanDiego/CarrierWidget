# Carrier Widget — Containerized Modern Android App

Transparent Home Screen Widget app built inside Docker containers, targeting **`aarch64` (`arm64-v8a`) Pixel 11** (**`minSdk = 37`**, Android 17+) while building and testing on **`x86_64`**.

> **Engineering & Agent Onboarding Guide:** See **[ARCHITECTURE.md](ARCHITECTURE.md)** for the full package map, subsystem data flows, `./dev` command reference, debugging playbook, and feature recipes.

- **Square `1×1 – 2×2` Transparent Widget (`CarrierWidgetProvider`)**:
  - **Zero-polling event-driven lifecycle (`updatePeriodMillis="0"`)**: Disables 30-minute blind periodic polling in favor of persistent in-process Wi-Fi & Cellular `ConnectivityManager.NetworkCallback`s scoped to `NET_CAPABILITY_INTERNET` (preventing background IMS-only cellular wakeup loops) with in-process Wi-Fi `onCapabilitiesChanged` signature filtering (suppressing RSSI/bandwidth wakeups), a dynamic `ACTION_AIRPLANE_MODE_CHANGED` receiver, inactive-transport single-shot `PendingIntent` fallbacks across process death (`WidgetNetworkMonitor`), carrier-config/data-subscription/boot/package broadcasts, and a **`3–8s` debounced** `JobScheduler` refresh (`WidgetRefreshScheduler` / `WidgetRefreshJobService`) that skips `RemoteViews` and logo work unless `WidgetStateStore` detects a meaningful change in carrier identity, service/airplane state, roaming state, Wi-Fi connection/SSID/channel/frequency, or MLO links (while tap-to-refresh, widget resize, locale change, and explicit UI actions update immediately).
  - **Scalable `1×1` – `2×2` footprint (`40dp × 40dp` `minResizeWidth`/`minResizeHeight`, `110dp × 110dp` default size)**: Renders with a transparent root background (`@android:color/transparent`) and resizable `2×2` target cells (`targetCellWidth="2"`, `targetCellHeight="2"`), automatically scaling overlay text down (`12sp` / `10sp`) when resized to compact `1×1` bounds.
  - **4-tier square-only logo discovery waterfall & status backdrops**: Renders instantly offline-first from cache or deterministic translucent (`alpha = 72`, ~28% opacity) vector emblems (T-Mobile, Verizon, AT&T, Google Fi, Mint, NTT DOCOMO, Swisscom, Vodafone, Orange, Telstra, plus deterministic fallback emblems for any global MVNO), then asynchronously upgrades in the background using a strict square-only waterfall (`aspectRatio <= 1.45` verified on both metadata and decoded bitmap dimensions):
    1. **Wikidata** square emblems (`P8972` small/square logo or near-square `P154` logo via **Wikimedia Commons** `imageinfo`), rejecting wide horizontal wordmarks,
    2. **iTunes Search API** official carrier `512×512` square app icon (with country-scoped lookup and translucent `22%` squircle corner masking for full-bleed opaque icons in `ProviderLogoRenderer`),
    3. **Wikimedia Commons** square icon search (`list=search&srnamespace=6`, `aspectRatio <= 1.35`),
    4. **Strict square fallback**: preserves the square procedural brand emblem rather than falling back to wide wordmarks.
    - When cellular service is unavailable or Airplane Mode is enabled, displays a dedicated translucent **No Service** (circle + slash) or **Airplane Mode** backdrop icon without triggering remote logo fetches, and hides the carrier text overlay.
  - **Physical cellular network operator resolution**: Identifies the actual registered physical cellular network using active data subscription PLMN (`networkOperator` + `PLMN_OPERATOR_NAMES` lookup, falling back to `networkOperatorName` — never `simOperator*`), `ServiceState`, `AIRPLANE_MODE_ON`, roaming state, and ISO country code (`CarrierIdentity`).
  - **Persistent TTL/LRU cache (`filesDir/provider_logos/`)**: Stores rendered **`360×360` square** translucent (`alpha = 72`, ~28% opacity) PNGs (versioned `_a72_v4` cache keys) and `.meta` sidecars across app restarts and widget updates with a **30-day TTL** for official remote logos, **24-hour TTL** for procedural fallbacks / negative lookups (with 5-minute network-error retry backoff), and **50-entry / 20 MB** disk LRU eviction.
  - **Two-tier centered overlay**: Displays the plain-text mobile provider name (`16sp` bold, `12sp` in `1×1`; hidden when out of service or in Airplane Mode) above a multi-line Wi-Fi overlay (`14sp` bold, `10sp` in `1×1`; hidden when Wi-Fi is disconnected) formatted cleanly as `<SSID>\n<Band>: Ch <ch>` (e.g. `5 GHz: Ch 36` in `2×2`, `5G: Ch 36` in `1×1`, with no `"(MLO)"` suffix or MHz clutter).
  - **Wi-Fi 7 Multi-Link Operation (MLO) support**: When connected over Wi-Fi 7 MLO (2+ associated links via `WifiInfo.associatedMloLinks` / `affiliatedMloLinks`), displays `<SSID>` followed by every active/idle link as `<Band>: Ch <ch>` or `<Band>: Ch <ch> (idle)` (compact `<shortBand>: Ch <ch>` in `1×1`), automatically scaling text down (`12.5sp` in `2×2`, `9sp` in `1×1`) for 3+ links across up to `5` lines.
  - **Long-press Widget Settings (`reconfigurable|configuration_optional`)**: Long-pressing the home screen widget exposes a launcher **Settings** action (`android:configure=".MainActivity"`) to open the companion screen without blocking initial widget placement. Two persistent widget toggles (`WidgetPreferences`) update the home screen widget immediately:
    - **Greyscale Network Icon**: Switches the translucent carrier backdrop between full color and translucent greyscale.
    - **Use SIM Provider for Icon**: Chooses whether the backdrop icon reflects the SIM provider (`simCarrier`) or the currently registered physical cellular network (while the carrier text overlay continues to show the physical network).
- **Companion Preview & Setup (`MainActivity`)**:
  - Live square `2×2` (`180dp × 180dp`) transparent widget preview over toggleable light/dark wallpapers, **`Simulate MLO`** preview switch (overlaying a 3-link 5 GHz / 6 GHz / idle 2.4 GHz Wi-Fi 7 MLO connection with per-link diagnostics), **`Random`** global carrier button next to **`Live`** (cycling across 30+ worldwide providers) plus preset chips (including **No Service** and **Airplane Mode**), live cache diagnostics (logo source, remaining TTL, disk usage, MCC/MNC & roaming tags), location permission prompts (needed on Android 10–17 to read Wi-Fi SSID/frequency), cache controls, and one-tap **Add Widget to Home Screen**.
- **Zero host tools needed:** JDK 21, Gradle 9.6, Android SDK, `adb`, and the KVM emulator all run inside containers with host bind mounts under `.container-data/`.

## Quick Start

```bash
# 1. Build android-dev container and generate ./gradlew (one-time)
./dev init

# 2. Build debug APK (packages arm64-v8a + x86_64)
./dev build

# 3. Run unit + Robolectric Compose/Widget tests on JVM (no emulator needed)
./dev test

# 4. Run Android Lint
./dev lint
```

## Browser-Viewed KVM Emulator (`x86_64`)

```bash
# Boot emulator (first run builds emulator image)
./dev emu-up

# Open in browser:
#   http://localhost:6080/vnc.html?autoconnect=true&resize=scale

# Install and launch companion app, then tap "Add Widget to Home Screen"
# (or long-press the launcher home screen -> Widgets -> Carrier Widget)
./dev install
```

## Deploying to Physical Pixel 11 (`aarch64` / `arm64-v8a`)

### Option A: Wireless Debugging (Recommended)
1. On Pixel 11: **Settings → Developer options → Wireless debugging → Pair device with pairing code**.
2. Pair once (RSA key is saved in `.container-data/android`):
   ```bash
   ./dev adb-pair 192.168.x.x:<pair-port>
   ```
3. Connect and install:
   ```bash
   ./dev adb-connect 192.168.x.x:<connect-port>
   ./dev install
   ```

### Option B: USB Cable
```bash
./dev --usb adb devices
./dev --usb install
```

## Release Builds (`arm64-v8a` for Pixel 11)

Release builds package `arm64-v8a` with 16 KB page alignment (`useLegacyPackaging = false`). Note that `app-release-unsigned.apk` must be signed before installing on a device (see [ARCHITECTURE.md](ARCHITECTURE.md#output-artifact-paths--release-signing)).

```bash
./dev release-arm64   # app/build/outputs/apk/release/app-release-unsigned.apk
./dev bundle          # app/build/outputs/bundle/release/app-release.aab
```

## Bind-Mounted Storage Layout (`.container-data/`)

| Host Directory | Container Path | Purpose |
| :--- | :--- | :--- |
| `.container-data/gradle` | `android-dev:/home/dev/.gradle` | Gradle wrapper & Maven dependency cache |
| `.container-data/android` | `android-dev:/home/dev/.android` & `android-emulator:/home/emu/.android` | ADB keys & emulator authorization |
| `.container-data/emulator-avd` | `android-emulator:/home/emu/avd` | Emulator AVD disk & snapshots |
