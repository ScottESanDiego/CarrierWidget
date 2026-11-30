# Architecture & Engineering Guide — Carrier Widget

This document is the onboarding and engineering reference for **Carrier Widget** (`com.example.androidappbuild`). Every file path, version, constant, and command below reflects the live repository.

---

## 1. Project Overview & Constraints

### What the App Does
Carrier Widget provides two surfaces in a single Android APK:
1. **Home Screen AppWidget (`CarrierWidgetProvider`)**: A transparent, resizable `1×1`–`2×2+` widget (`40dp × 40dp` minimum resize, `110dp × 110dp` default `2×2` footprint) that displays a translucent (`alpha = 72`, ~28% opacity) square carrier logo backdrop overlaid with plain-text physical cellular operator name and connected Wi-Fi SSID / band / channel (including Wi-Fi 7 Multi-Link Operation links).
2. **Companion Preview & Setup App (`MainActivity` + `WidgetPreviewScreen`)** shows live `1×1` and `2×2` widget previews over dark/light wallpaper gradients. It includes carrier presets, a `Simulate MLO` toggle, network and cache diagnostics, Fine and Background location permission prompts, and home-screen widget pinning.

### Target Platform & Toolchain
| Setting | Value | Source |
| :--- | :--- | :--- |
| Application ID / Namespace | `com.example.androidappbuild` | `app/build.gradle.kts` |
| Release version | `1.0.2` (version code `3`) | `app/build.gradle.kts` |
| `minSdk` / `targetSdk` | `37` (Android 17+) | `app/build.gradle.kts` |
| `compileSdk` | `37.2` (`release(37) { minorApiLevel = 2 }`) | `app/build.gradle.kts` |
| Debug ABIs | `arm64-v8a`, `x86_64` (Pixel 11 + local KVM emulator) | `app/build.gradle.kts` |
| Release ABI | `arm64-v8a` (Pixel 11 / `aarch64`) | `app/build.gradle.kts` |
| 16 KB Page Alignment | `packaging.jniLibs.useLegacyPackaging = false` | `app/build.gradle.kts` |
| JDK / Java Bytecode | OpenJDK 21 in container; `JavaVersion.VERSION_17` source/target | `docker/Dockerfile.dev`, `app/build.gradle.kts` |
| Gradle / AGP / Kotlin | Gradle `9.9.3` · AGP `9.5.3` (built-in Kotlin) · Kotlin `2.4.21` | `gradle/wrapper/gradle-wrapper.properties`, `gradle/libs.versions.toml` |
| Jetpack Compose BOM | `2026.11.01` (`core-ktx 1.19.1`, `activity-compose 1.13.0`) | `gradle/libs.versions.toml` |
| Runtime version alignment | Lifecycle `2.11.1`, Coroutines BOM `1.11.0`, Serialization BOM `1.13.0` | `app/build.gradle.kts`, `gradle/libs.versions.toml` |
| Unit / UI Test Stack | JUnit `4.13.2`, `androidx.test.ext:junit 1.3.0`, Robolectric `4.18.1` | `gradle/libs.versions.toml` |

### Host Environment Constraint (Container-Only Tooling)
- **Zero host Android/JVM tools:** No JDK, Gradle, Android SDK, or `adb` is required or assumed on the host machine.
- **All builds, tests, lint, ADB, and emulator runs execute inside Docker Compose** via the `./dev` wrapper script (`docker-compose.yml` + optional `docker-compose.usb.yml`).
- **Host bind mounts only (no Docker named volumes):** Persistent caches and state live under `container-data/` (gitignored):
  - `container-data/gradle` → `android-dev:/home/dev/.gradle`
  - `container-data/android` → `android-dev:/home/dev/.android` & `android-emulator:/home/emu/.android`
  - `container-data/emulator-avd` → `android-emulator:/home/emu/avd`
  - Gradle and Kotlin project caches use `container-data/gradle-project-cache` and `container-data/kotlin-project-cache`.
- **Tool downloads** use the Gradle wrapper distribution checksum and a shared checksum-verified SDK Command-line Tools 23.0 installer. The emulator image requires API 37. Gradle file watching is disabled because its probing path is fixed in the checkout.

---

## 2. Repository & Package Map

```text
CarrierWidget/
├── dev                                 # Main CLI wrapper for Docker Compose, Gradle, ADB, and emulator
├── docker-compose.yml                  # Services: android-dev (build/test/adb) & android-emulator (KVM + noVNC)
├── docker-compose.usb.yml              # Optional --usb override (/dev/bus/usb + c 189:* rmw cgroup rule)
├── docker/
│   ├── Dockerfile.dev                  # Ubuntu 24.04 + JDK 21 + Android SDK (API 37.2)
│   ├── Dockerfile.emulator             # Ubuntu 24.04 + Xvfb + Fluxbox + x11vnc + noVNC + 16 KB x86_64 AVD image
│   └── emulator-entrypoint.sh          # KVM check, AVD creation (pixel_test), VNC/:6080 & ADB/:5557->:5555 bridge
├── build.gradle.kts                    # Root plugins (android-application, compose-compiler)
├── settings.gradle.kts                 # Repositories & :app module include
├── gradle.properties                   # Parallel, build cache, configuration cache, non-transitive R class
├── gradle/
│   ├── libs.versions.toml              # Centralized version catalog
│   └── wrapper/gradle-wrapper.properties
├── README.md                           # Quick-start & feature overview
├── ARCHITECTURE.md                     # This engineering guide
└── app/
    ├── build.gradle.kts                # SDK 37.2, ABI filters, 16 KB jniLibs, Robolectric JVM args, deps
    ├── proguard-rules.pro              # Project-specific R8 rules
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml     # Permissions, MainActivity, WidgetRefreshJobService, CarrierWidgetProvider
        │   ├── java/com/example/androidappbuild/
        │   │   ├── MainActivity.kt                         # Companion activity, live listeners, presets, pinning
        │   │   ├── network/
        │   │   │   ├── CarrierDirectory.kt                # Downloads and caches the worldwide AOSP carrier directory
        │   │   │   ├── CarrierDirectoryParser.kt          # Extracts unambiguous, unconditional MCC/MNC entries
        │   │   │   ├── NetworkSnapshot.kt                  # CarrierIdentity, WifiStatus, WifiLinkInfo, NetworkSnapshot
        │   │   │   ├── WifiChannelMapper.kt                # 2.4/5/6 GHz freq<->channel, ScanResult bands, SSID cleanup
        │   │   │   └── NetworkInfoRepository.kt            # Physical PLMN resolution, ServiceState, WifiInfo & MLO extraction
        │   │   ├── logo/
        │   │   │   ├── ProviderLogoCatalog.kt              # Generated emblems and market-scoped logo keys
        │   │   │   ├── ProviderLogoRenderer.kt             # Translucent 360x360 vector/status emblems & 22% squircle clip
        │   │   │   ├── ProviderLogoCache.kt                # L1 LruCache + L2 filesDir/provider_logos/ TTL/LRU cache
        │   │   │   ├── LogoUpgradeCoordinator.kt          # Shared expiry checks, deduplication, and retry backoff
        │   │   │   ├── LogoUpgradeJobService.kt            # Network-constrained artwork job (4205)
        │   │   │   └── RemoteCarrierLogoFetcher.kt         # 4-tier square-only Wikidata/iTunes/Commons HTTP waterfall
        │   │   ├── widget/
        │   │   │   ├── CarrierWidgetProvider.kt            # AppWidgetProvider, RemoteViews builder, async logo upgrade
        │   │   │   ├── WidgetRefreshReceiver.kt            # Private refresh signals and protected telephony broadcasts
        │   │   │   ├── WidgetUpdateEngine.kt               # Serial cached rendering and independent logo expiry checks
        │   │   │   ├── WidgetNetworkMonitor.kt             # Wi-Fi, cellular and default-network callbacks, airplane receiver, PendingIntent fallback
        │   │   │   ├── WidgetPreferences.kt                # Persistent SharedPreferences for widget icon settings (greyscale & SIM provider icon)
        │   │   │   ├── WidgetRefreshScheduler.kt           # Debounced refresh (4201/4206), maintenance (4202/4203), Airplane Mode watch (4204)
        │   │   │   ├── WidgetRefreshJobService.kt          # Executes non-forced refreshes and schedules maintenance successors
        │   │   │   └── WidgetStateStore.kt                 # SharedPreferences length-prefixed state fingerprint diffing
        │   │   └── ui/
        │   │       ├── WidgetPreviewScreen.kt              # Compose preview UI, widget settings card, simulator chips, diagnostics, actions
        │   │       └── theme/Theme.kt                      # Material 3 AndroidAppbuildTheme (dynamic color)
        │   └── res/
        │       ├── layout/widget_carrier_status.xml        # Transparent FrameLayout + ImageView + centered TextViews
        │       ├── layout/widget_picker_preview.xml        # Static sample for the launcher picker
        │       ├── xml/carrier_widget_info.xml             # AppWidget metadata (110dp, minResize 40dp, updatePeriodMillis=0, reconfigurable Settings)
        │       ├── xml/backup_rules.xml                    # Backs up widget settings
        │       ├── mipmap-anydpi/ic_launcher.xml           # Adaptive launcher icon
        │       ├── mipmap-anydpi/ic_launcher_round.xml     # Round adaptive launcher icon
        │       ├── drawable/ic_launcher_background.xml     # Gradient dark background vector
        │       ├── drawable/ic_launcher_foreground.xml     # 3 Wi-Fi arcs + 4 cellular signal bars vector
        │       ├── drawable/ic_launcher_monochrome.xml     # Monochrome themed icon vector
        │       └── values/{strings.xml,themes.xml}         # App strings & Material NoActionBar base theme
        └── test/java/com/example/androidappbuild/
            ├── CarrierDirectoryTest.kt                     # Directory parsing and display names
            ├── WifiChannelMapperTest.kt                    # Pure JVM: channel math, SSID cleanup, overlay format
            ├── ProviderLogoCacheTest.kt                    # Robolectric (NATIVE): rendering, status icons, TTL/SWR, disk LRU
            ├── RemoteCarrierLogoFetcherTest.kt             # Robolectric (NATIVE): 4-tier waterfall, aspect-ratio gate, IO errors
            ├── CarrierWidgetProviderTest.kt                # Robolectric: RemoteViews sizing/visibility, broadcasts, JobScheduler
            ├── WidgetStateStoreTest.kt                     # Robolectric: fingerprint diffing & linkId invariance
            └── WidgetPreviewScreenTest.kt                  # Robolectric Compose UI: preview rendering, MLO switch, chips
```

---

## 3. Core Subsystems & Data Flows

### 3.1 Cellular & Wi-Fi 7 MLO State (`network/`)

`NetworkInfoRepository.getNetworkSnapshotBlocking(timeoutMs = 1000L)` produces an immutable `NetworkSnapshot(carrier: CarrierIdentity, wifi: WifiStatus)`.

#### Physical Cellular Operator & Service State Resolution
1. **Airplane Mode check first** reads `Settings.Global.AIRPLANE_MODE_ON`. If non-zero, it returns `CarrierIdentity.airplaneMode()`.
2. **Active data subscription** comes from `SubscriptionManager.getActiveDataSubscriptionId()`, with the configured default as a fallback. Each snapshot reads carrier, radio technology, and SIM details through the same subscription-pinned `TelephonyManager`.
3. **Packet registration** comes from the subscription’s sanitized service-state callback. The model distinguishes registered, unregistered, and unknown service. A reported carrier name can appear while registration is still unknown.
4. **Physical network operator (never `simOperator*`):** Reads `networkOperator` (5–6 digit PLMN MCC+MNC) and `networkOperatorName` (plus `isNetworkRoaming` and `networkCountryIso`). It intentionally **never** reads `simOperator` or `simOperatorName` so MVNO SIM overrides reflect the actual registered physical cellular network.
5. **PLMN lookup** uses the latest directory on AOSP’s main branch. `CarrierDirectory` downloads it in the background and uses entries that identify a network by MCC/MNC alone. It omits ambiguous codes and SIM-specific rules. When the directory has no current match, the app uses `networkOperatorName`. [AOSP carrier directory](https://android.googlesource.com/platform/packages/providers/TelephonyProvider/+/refs/heads/main/assets/latest_carrier_id/carrier_list.textpb)
6. **Directory freshness** comes from on-demand downloads through normal widget and live preview updates. The app checks after seven days, retries failed downloads after 15 minutes, and can use the last successful download for up to 14 days. A changed directory requests a new widget and live preview refresh. The HTTPS request downloads the full public directory without sending the device’s operator codes.

#### Wi-Fi & Wi-Fi 7 MLO Extraction
1. **Connection gate** checks `cm.activeNetwork` for `TRANSPORT_WIFI`. If the active network has no Wi-Fi transport, it returns `WifiStatus(connected = false)`.
2. **`WifiInfo` collection** uses the following sources.
   - Stage 1 uses the shared location-aware observation for the current Wi-Fi network when permissions allow, then falls back to `getNetworkCapabilities()`.
   - Stage 2 uses a cold-start callback when no shared observation is available and permissions permit it. It targets the current Wi-Fi network when Android exposes it and waits up to one second.
   - Stage 3 reads legacy `WifiManager.connectionInfo` only when the SSID or frequency is still missing.
3. **MLO link extraction (`extractMloLinks`):** Reads `wifiInfo.associatedMloLinks.ifEmpty { wifiInfo.affiliatedMloLinks }`, retains only `MLO_LINK_STATE_ACTIVE` and `MLO_LINK_STATE_IDLE`, maps `ScanResult` band constants via `WifiChannelMapper.bandLabelFromScanResultBand()`, deduplicates by `(band, channel)` (preferring `ACTIVE`), and sorts `ACTIVE` first, then ascending `frequencyMhz`, then `channel`.

#### Overlay Formatting & Disconnected Visibility
- **Line format (`WifiLinkInfo.formatLine(context, compact)`):** Localized band and channel text with an idle label when applicable.
  - Full (`2×2`): `5 GHz: Ch 36`, `6 GHz: Ch 37`, `2.4 GHz: Ch 6 (idle)`.
  - Compact (`1×1`): `5G: Ch 36`, `6G: Ch 37`, `2.4G: Ch 6 (idle)` via `WifiChannelMapper.shortBandLabel()`.
  - **No `"(MLO)"` suffix and no MHz values** are shown in the widget overlay.
- **Multi-link vs single-link (`WifiStatus.formatOverlayText(context, compact)`):**
  - Disconnected (`!connected`) → returns `null` → `@id/widget_wifi_info` is set to `View.GONE`.
  - MLO (`displayMloLinks.size > 1`) → `"<SSID>\n<link1>\n<link2>..."`.
  - Single link → `"<SSID>\n<Band>: Ch <ch>"` (or `"Wi-Fi (grant location for SSID)"` if both SSID and channel are unavailable).
- **Cellular visibility** uses the carrier name when available. Airplane Mode and confirmed loss of service use status artwork. The preview can show when Android has yet to report the name or registration.
- **Responsive typography (`buildRemoteViews`):** `isCompact = (minW in 1..89) || (minH in 1..89)`.
  - The carrier name and SSID use upright bold at `13sp` (compact) or `16sp` (normal).
  - Mobile network type and Wi-Fi band and channel details use upright regular at `11sp` (compact) or `14sp` (normal), reduced to `10sp` or `12.5sp` when there are three or more MLO links. The Wi-Fi overlay has a five-line limit.
  - `NetworkInfoRepository` reads the active data subscription’s radio technology with `TelephonyManager.dataNetworkType` and `READ_BASIC_PHONE_STATE`. A data connection callback requests a refresh on a technology change. Unknown types are hidden.

---

### 3.2 4-Tier Square Logo Discovery & Disk Cache (`logo/`)

```text
getImmediate(carrier)
  ├── L1 LruCache hit (and disk .png exists) ──► return bitmap + needsRemoteRefresh
  ├── L2 disk .png hit ────────────────────────► decode, warm L1, return + needsRemoteRefresh
  └── Miss ────────────────────────────────────► ProviderLogoRenderer.render(spec, 360x360, alpha=72)
                                                 persist .png + .meta, enforce disk LRU
                                                 return (needsRemoteRefresh = !isStatusIcon)

If needsRemoteRefresh && hasCellularService && !isAirplaneMode:
  RemoteCarrierLogoFetcher.fetchLogo(carrier)
    ├── Tier 1: Wikidata wbsearchentities -> P8972 / square P154 -> Commons imageinfo (AR <= 1.45)
    ├── Tier 2: iTunes Search API (country-scoped, then global) -> 512x512 app icon (22% squircle clip if opaque corners)
    ├── Tier 3: Wikimedia Commons list=search (srnamespace=6, AR <= 1.35, carrier token match)
    └── Tier 4: decodeSquareBitmap (AR <= 1.45) gate -> NotFound keeps square procedural emblem
```

#### Discovery Waterfall Details (`RemoteCarrierLogoFetcher`)
- **Pre-flight skip** returns `LogoFetchResult.NotFound` for Airplane Mode, No Service, or a blank carrier name.
- **HTTP transport (`UrlConnectionHttpFetcher`):** `HttpURLConnection`, `CONNECT_TIMEOUT_MS = 5_000`, `READ_TIMEOUT_MS = 8_000`, `MAX_REDIRECT_HOPS = 4`, `MAX_PAYLOAD_BYTES = 2 MB`, custom `User-Agent: CarrierWidgetAndroid/1.0 (https://github.com/local/carrier-widget)`.
- **Tier 1 (Wikidata)** searches the carrier name, then appends `mobile` and `telecom` on retries. It requires a brand match in the entity label or returned alias, filters out non-telecom results, and boosts country matches. For the top three entities it checks `P8972` and `P154` logos via Commons `imageinfo`, with an aspect ratio limit of `1.45`.
- **Tier 2 (iTunes Search API)** searches the country storefront, then tries globally. It matches the carrier in `sellerName` or `trackName`, gives preference to primary account apps and utilities, and downloads `artworkUrl512` with `artworkUrl100` as a fallback.
- **Tier 3 (Wikimedia Commons search):** Queries `list=search&srnamespace=6` with `"\"$carrierName\" (icon OR symbol OR logo)"` (`COMMONS_SEARCH_LIMIT = 5`), enforces carrier token match and `aspectRatio <= 1.35`.
- **Tier 4 (Strict square gate)** checks the image header before allocating bitmap pixels. It rejects dimensions over the pixel cap or with an aspect ratio over 1.45, then samples accepted artwork close to the rendering size.
- **Brand matching** compares complete words after Unicode, case, and punctuation normalization. It accepts `T-Mobile`, `T Mobile`, and `TMobile` for the same brand. `Mint Mobile` and `mintmobile` fail for those requests.

#### Rendering & Status Backdrops (`ProviderLogoCatalog` & `ProviderLogoRenderer`)
- **Generated carrier emblems** derive their monogram, colors, and shape from the carrier name.
- **Canvas defaults:** `360×360` ARGB_8888, uniform translucency `alpha = 72` (~28% opacity) via `Canvas.saveLayerAlpha(...)` so overlapping strokes never double-darken.
- **Remote bitmap processing (`renderRemoteBitmap`):** Trims outer transparent (`alpha <= 12`) and opaque near-white borders (`trimWhitespaceBounds`) and scales the content to fill `100%` of `360×360` while preserving aspect ratio. If all four corners of the trimmed bounds are opaque (`alpha >= 245`, e.g., iTunes 512×512 app icons), clips with a `22%` rounded-rectangle squircle (`SQUIRCLE_CORNER_RATIO = 0.22f`).
- **Greyscale rendering (`toGrayscale`):** Desaturates and lifts luminance (`[0..255]` → `[135..237]`) while preserving alpha and internal contrast so dark brand colors remain clearly legible on dark wallpapers.
- **Status backdrops:**
  - `EmblemStyle.NO_SERVICE` (key `status_no_service`): Muted slate (`#94A3B8`/`#CBD5E1`) circle + diagonal slash, no radial halo.
  - `EmblemStyle.AIRPLANE_MODE` (key `status_airplane_mode`): Muted slate airplane silhouette, no radial halo.
  - Both status backdrops skip remote refresh (`needsRemoteRefresh = false`) and receive the 30-day TTL.

#### Two-Level Cache (`ProviderLogoCache`)
| Parameter | Constant / Value |
| :--- | :--- |
| L1 Memory Cache | Process-wide 4 MiB bitmap budget shared by color and greyscale variants |
| L2 Disk Directory | `filesDir/provider_logos/` (`.png` + Java `Properties` `.meta`, atomic `.tmp` rename) |
| Cache Key Format | `${baseKey}_${widthPx}x${heightPx}_a${alpha}_v6` (e.g. `mcc310_tmobile_360x360_a72_v6`). The base key uses the normalized brand and MCC, with ISO country as a fallback when the MCC is unavailable. |
| Default Dimensions / Alpha | `360×360`, `alpha = 72` |
| Remote Logo TTL (SWR) | `DEFAULT_REMOTE_TTL_MS = 30 days` |
| Fallback / Not-Found TTL | `DEFAULT_FALLBACK_TTL_MS = 24 hours` |
| Disk LRU Limits | `DEFAULT_MAX_DISK_ENTRIES = 50` entries, `DEFAULT_MAX_DISK_BYTES = 20 MB` (by `lastAccessedAtMs`) |
| Network Error Backoff | Shared 5-minute per-key retry backoff in `LogoUpgradeCoordinator` |

Routine expiry checks read cached metadata. Actual cache reads update recency in memory and throttle disk access-time writes. If the PNG or metadata cannot be committed, the artwork job applies retry backoff. The job uses the latest network assigned by Android for each queued lookup.

---

### 3.3 Widget Refresh and Process Recovery (`widget/`)

The launcher update timer is disabled (`android:updatePeriodMillis="0"`). Network events drive quick refreshes, and one-shot maintenance jobs recover missed changes while a widget is installed.

```text
Connectivity / Telephony / OS Events
  ├── Immediate (force = true):
  │     APPWIDGET_UPDATE, ACTION_REFRESH_WIDGET (tap), ACTION_LOCALE_CHANGED, onAppWidgetOptionsChanged (resize)
  │       └──► CarrierWidgetProvider.updateAsync() -> performWidgetUpdate(force = true)
  │
  └── Debounced (3s minimum delay, 8s requested deadline):
        Wi-Fi, cellular, and default-network callbacks
        PendingIntent network availability fallback and manifest broadcasts
          └──► Job 4201 or 4206

One-shot maintenance (60s minimum delay, 120s requested deadline)
  └──► Job 4202 or 4203 ──► schedule the other ID before refreshing

Airplane Mode setting changes
  └──► Job 4204 ──► refresh, then replace the job to keep watching

Refresh paths ──► restore missing listeners and read current state
  ├── Unchanged snapshot and artwork ──► check the logo expiry
  └── Changed snapshot or artwork, or forced refresh ──► publish cached artwork

Logo due for renewal ──► separate network-constrained job
  └── New artwork ──► update only surfaces still displaying the matching carrier
```

#### Key Implementation Details
- **`WidgetNetworkMonitor`:**
  - Registers two **separate** persistent in-process `ConnectivityManager.NetworkCallback`s, both scoped with `NET_CAPABILITY_INTERNET` (preventing background IMS-only `MMTEL` cellular networks from triggering wakeup loops): Wi-Fi (`TRANSPORT_WIFI` with `FLAG_INCLUDE_LOCATION_INFO`) and Cellular (`TRANSPORT_CELLULAR`).
  - **In-process RSSI/bandwidth suppression:** Wi-Fi `onCapabilitiesChanged` computes a lightweight `wifiCapabilitiesSignature` (cleaned SSID, positive frequency, active/idle MLO links) and silently drops unchanged callbacks without logging or scheduling a job; Cellular only handles `onAvailable` and `onLost` (omitting `onCapabilitiesChanged`).
  - The default-network callback detects a change to the network used by the app, including a switch from Wi-Fi to already-connected cellular data. It feeds the existing debounced refresh.
  - **`PendingIntent` fallback** arms only when a transport has no matching network. A one-time enumeration seeds new callbacks. Availability and loss callbacks then track each transport, including connected cellular behind Wi-Fi. App-specific refresh intents go to a private receiver.
  - `onDisabled()` unregisters callbacks and `PendingIntent`s, cancels refresh jobs `4201`–`4204` and `4206`, and clears `WidgetStateStore`.
- **Airplane Mode watch** observes the `Settings.Global.AIRPLANE_MODE_ON` content URI through `JobScheduler`. Android can start job `4204` independently of the app’s process. The service replaces the completed job with the same ID to carry changes that occurred during refresh into the next watch.
- **Quick refresh** keeps its original requested window while callbacks accumulate. The alternate job ID carries one pending follow-up during execution. The provider rechecks the binding before queued updates register monitors or publish.
- **Maintenance jobs** use alternating IDs so the next check can be queued before the current refresh starts. Widget setup, boot, package replacement, and normal refreshes can restart a missing schedule. The job runs offline and redraws only when the snapshot changes. Due logo downloads wait on network access in their own job. Android may defer maintenance beyond the requested deadline during idle or when job quotas apply.
- **`WidgetPreferences` & Long-press Widget Settings:**
  - `res/xml/carrier_widget_info.xml` declares `android:configure="com.example.androidappbuild.MainActivity"` and `android:widgetFeatures="reconfigurable|configuration_optional"`, and `AndroidManifest.xml` adds an `APPWIDGET_CONFIGURE` intent filter on `MainActivity` (which sets `RESULT_OK` with `EXTRA_APPWIDGET_ID` when launched from the launcher's long-press **Settings** action).
  - `WidgetPreferences` persists two toggles in `SharedPreferences("carrier_widget_prefs")`: **Greyscale Network Icon** (`isGrayscaleIcon`) and **Use SIM Provider for Icon** (`useSimProviderForIcon`). Toggling either immediately updates the preview and triggers `CarrierWidgetProvider.refreshAllWidgets()`.
  - Android cloud backup and device transfer include the widget preferences file. The downloaded carrier directory, logo files, and last network fingerprint are rebuilt on the new device.
- **`WidgetStateStore`:**
  - Persists the fingerprint and displayed artwork revision together in `SharedPreferences("carrier_widget_state")` after a refresh covers every installed instance. A rendering version prefix makes the widget redraw after a presentation change. The artwork revision lets maintenance publish a cached download after process death, even when the network is unchanged.
  - Length-prefixes fields so delimiters inside SSIDs or carrier names cannot collide. The fingerprint includes carrier and SIM registration, mobile technology, widget settings, and visible Wi-Fi values. It omits volatile MLO link IDs.

---

### 3.4 Companion Preview UI (`MainActivity.kt`, `ui/`)

- **Preview parity** uses the same overlay text sizes and Wi-Fi formatting as the home-screen widget. The `90dp` compact preview and `180dp` standard preview appear together when the available content width is at least `298dp`.
- The **Preview Settings** card groups the **Dark Wallpaper** switch and its current Light or Dark setting, the MLO simulator, and carrier logo controls. At narrower widths it also lets you switch between the two preview sizes.
- **Simulators & presets:**
  - `Live` (`selectedPreset = null`): Uses the real `NetworkInfoRepository` snapshot.
  - Carrier presets and `Random` show 5G below the simulated carrier name. The **Use SIM Provider for Icon** setting can apply the real SIM logo to those previews while the selected carrier name and 5G stay visible.
  - `Random`: Picks a non-repeating carrier from `MainActivity.RANDOM_CARRIER_POOL` (32 worldwide carriers).
  - Fixed preset chips (`MainActivity.PRESETS`): `T-Mobile`, `NTT DOCOMO`, `Swisscom`, `Vodafone`, `Orange`, `Telstra`, `Acme Wireless`, `No Service`, `Airplane Mode`.
  - `Simulate MLO` switch (`testTag = "simulate_mlo_switch"`): Overlays a 3-link Wi-Fi 7 MLO connection (`5 GHz Ch 36 Active`, `6 GHz Ch 37 Active`, `2.4 GHz Ch 6 Idle`, SSID fallback `"HomeWiFi7"`).
- **Live listeners (`onStart` / `onStop`)** share the widget’s Wi-Fi, cellular, and default-network observations while the preview is visible. Matching Wi-Fi signatures are suppressed. The preview saves selection and simulation state across activity recreation and uses an I/O executor for cache reads and clearing.
- **Permissions & pinning:** Sequential `ACCESS_FINE_LOCATION` (+ `ACCESS_COARSE_LOCATION`) → `ACCESS_BACKGROUND_LOCATION` launchers; one-tap `Add Widget to Home Screen` via `AppWidgetManager.requestPinAppWidget()`.

---

## 4. Build, Test, Lint, Release & Device Workflow

### `./dev` Command Reference

| Command | Action |
| :--- | :--- |
| `./dev init` | Build the `android-dev` Docker image and initialize the checked-in wrapper |
| `./dev build` | `./gradlew assembleDebug` (packages `arm64-v8a` + `x86_64`) |
| `./dev release-arm64` | `./gradlew assembleRelease` (targets Pixel 11 `arm64-v8a` only) |
| `./dev bundle` | `./gradlew bundleRelease` (builds release `.aab`) |
| `./dev test` | `./gradlew testDebugUnitTest` (all JVM + Robolectric unit/widget/Compose tests) |
| `./dev lint` | `./gradlew lintDebug` (Android Lint) |
| `./dev gradle <args...>` | Run any `./gradlew` task inside `android-dev` |
| `./dev shell` | Interactive bash shell inside `android-dev` |
| `./dev emu-up` | Build/start `x86_64` KVM emulator, connect ADB, print noVNC URL (`http://localhost:6080/vnc.html?autoconnect=true&resize=scale`) |
| `./dev emu-down` | Stop `android-emulator` container (preserves `container-data/emulator-avd`) |
| `./dev adb <args...>` | Run `adb` inside `android-dev` (honors `ANDROID_SERIAL` env var) |
| `./dev adb-pair <ip:port>` | Pair physical phone over Wireless Debugging (saves RSA key in `container-data/android`) |
| `./dev adb-connect <ip:port>` | Connect to a paired physical phone over Wi-Fi |
| `./dev install` | `./gradlew installDebug` and launch `com.example.androidappbuild/.MainActivity` |
| `./dev logcat` | Stream `adb logcat -s AndroidAppbuild:V AndroidRuntime:E` |
| `./dev down` | Stop all containers (preserves `container-data/`) |

### Output Artifact Paths & Release Signing
- **Debug APK (`./dev build`):** `app/build/outputs/apk/debug/app-debug.apk` (debug-signed, `arm64-v8a` + `x86_64`, ready for `adb install`).
- **Release APK (`./dev release-arm64`):** `app/build/outputs/apk/release/app-release-unsigned.apk` (`arm64-v8a` only, 16 KB page-aligned, **unsigned**). R8 optimizes code and resources. Keep `app/build/outputs/mapping/release/mapping.txt` with each distributed APK for stack trace decoding.
- **Release AAB (`./dev bundle`):** `app/build/outputs/bundle/release/app-release.aab`.
- **Signing note for tester distribution:** Android refuses to install an unsigned release APK. To distribute `arm64-v8a` release builds to testers, either add a `signingConfigs.release` block reading a local `.jks`/`.keystore` file (already ignored by `.gitignore`) or open `./dev shell` and sign the built APK with `apksigner`:
  ```bash
  # Inside `./dev shell`:
  /opt/android-sdk/build-tools/37.0.0/apksigner sign \
    --ks /workspace/release.keystore \
    --out app/build/outputs/apk/release/app-release-signed.apk \
    app/build/outputs/apk/release/app-release-unsigned.apk
  ```

### Physical Device Deployment (Wireless vs. USB ADB)
- **Wireless ADB (recommended):** Pair once via `./dev adb-pair <ip:pair-port>`, then `./dev adb-connect <ip:connect-port>` and `./dev install`. When both the emulator and a physical phone are connected, select the target with `ANDROID_SERIAL=<ip:port> ./dev install`.
- **USB ADB (`--usb`):** Pass `--usb` before the subcommand (`./dev --usb adb devices`, `./dev --usb install`) to mount `/dev/bus/usb` via `docker-compose.usb.yml`.
  - **Host ADB conflict note:** Only one `adb` server can claim a USB device at a time. If a host `adb` daemon is running, run `adb kill-server` on the host before invoking `./dev --usb ...` (and run `./dev adb kill-server` or `./dev down` if switching back to host ADB).

---

## 5. Debugging & Diagnostics Playbook

### Logcat Filtering
All app components log under tag `AndroidAppbuild`. Run `./dev logcat` (equivalent to `adb logcat -s AndroidAppbuild:V AndroidRuntime:E`).

Key log signatures to look for:
- `WidgetNetworkMonitor: registered callback for transport=<type>`
- `WidgetNetworkMonitor: armed PendingIntent fallback request=<request code>`
- `WidgetNetworkMonitor: onAvailable transport=<type>` / `onLost transport=<type>` / `Wi-Fi capabilities changed`
- `WidgetRefreshScheduler: scheduled debounced refresh job=<4201 or 4206> result=1`
- Maintenance jobs use IDs `4202` and `4203`. Look for `armed airplane mode watch job=4204` and `onStartJob job=4204` to verify Airplane Mode updates.
- `CarrierWidgetProvider: update applied carrier=... hasCell=... airplane=... wifiConnected=...`
- `RemoteCarrierLogoFetcher: fetching logo for '...' (country=...)` → `hit tier=Wikidata|iTunes|Commons` / `NotFound` / `NetworkError` / `skipping fetch`

### Useful `adb shell` Inspection Commands
Run any of these via `./dev adb shell "<cmd>"` (prefix with `ANDROID_SERIAL=<serial>` if multiple devices are connected):

```bash
# 1. Inspect bound AppWidget instances, sizes, and provider metadata
./dev adb shell "dumpsys appwidget | grep -A 25 androidappbuild"

# 2. Check pending and recent refresh jobs (4201–4204, 4206)
./dev adb shell "dumpsys jobscheduler | grep -A 25 androidappbuild"

# 3. Inspect active network capabilities & Wi-Fi 7 MLO links
./dev adb shell "dumpsys connectivity | grep -A 20 'Active default network'"
./dev adb shell "dumpsys wifi | grep -E 'mWifiInfo|SSID|freq|MLO|Affiliated'"

# 4. Inspect persisted fingerprint state (debug builds only)
./dev adb shell "run-as com.example.androidappbuild cat shared_prefs/carrier_widget_state.xml"

# 5. Inspect disk logo cache entries and .meta sidecars (debug builds only)
./dev adb shell "run-as com.example.androidappbuild ls -lh files/provider_logos/"
./dev adb shell "run-as com.example.androidappbuild head -n 20 files/provider_logos/*.meta"

# 6. Toggle airplane mode to exercise the setting watcher
./dev adb shell "cmd connectivity airplane-mode enable"   # or disable
```

### Common Pitfalls
1. **AGP 9.5 built-in Kotlin:** Do **not** add `org.jetbrains.kotlin.android` to `plugins {}`. AGP `9.5.0` compiles Kotlin natively; only `com.android.application` and `org.jetbrains.kotlin.plugin.compose` belong in `app/build.gradle.kts`.
2. **Robolectric `@GraphicsMode(GraphicsMode.Mode.NATIVE)`:** Any Robolectric test that inspects rendered `Bitmap` pixels, alpha channels, or PNG encode/decode (`ProviderLogoCacheTest`, `RemoteCarrierLogoFetcherTest`) must annotate the test class with `@GraphicsMode(GraphicsMode.Mode.NATIVE)` and `@Config(sdk = [37])`. `app/build.gradle.kts` also passes `--add-opens=java.base/jdk.internal.access=ALL-UNNAMED` to unit test JVMs for Java 21 compatibility.
3. **Separate transport requests** let `WidgetNetworkMonitor` track Wi-Fi and cellular availability independently and give each its own fallback.
4. **`PendingIntent` network callbacks** can fire immediately when a matching network is already available. Arm the fallback only for transports without a matching network.
5. **Airplane Mode broadcasts can be deferred:** Android may queue dynamic broadcasts while the app is cached. The companion app listens while visible, and the widget uses the system-scheduled setting watch.
6. **Wi-Fi SSID redaction:** Without `ACCESS_FINE_LOCATION` (foreground) and `ACCESS_BACKGROUND_LOCATION` (background widget updates), Android returns `<unknown ssid>`. `NetworkCallback`s that read `WifiInfo` must also pass `ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO`.

---

## 6. Where to Add Features

### Recipe A: Investigate a Physical PLMN (MCC+MNC) Lookup
1. Check the active subscription’s registered MCC/MNC against the upstream AOSP carrier directory.
2. Check whether the directory rule requires SIM attributes or names more than one carrier for that code. The widget uses Android’s reported network name in either case.
3. For parser changes, add a fixture to `CarrierDirectoryTest.kt` and run `./dev test`.

### Recipe B: Add a New Widget Data Field
1. Add the field to `CarrierIdentity`, `WifiStatus`, or `NetworkSnapshot` in `network/NetworkSnapshot.kt`.
2. Populate it in `network/NetworkInfoRepository.kt`.
3. **Update `WidgetStateStore.fingerprint()`** in `widget/WidgetStateStore.kt` so debounced (`force = false`) updates detect changes to the new field.
4. Render it in `widget/CarrierWidgetProvider.kt` (`buildRemoteViews`), `res/layout/widget_carrier_status.xml`, and `ui/WidgetPreviewScreen.kt` (to keep companion preview parity).
5. Add tests in `WidgetStateStoreTest.kt`, `CarrierWidgetProviderTest.kt`, and `WidgetPreviewScreenTest.kt`, then run `./dev test` and `./dev lint`.

### Recipe C: Change Logo Rendering or Cache Format
1. Modify `logo/ProviderLogoRenderer.kt` (or default dimensions/alpha in `logo/ProviderLogoCache.kt`).
2. **Bump the version suffix** in `ProviderLogoCache.buildFullKey()` so existing installs regenerate their cached PNGs.
3. Update `ProviderLogoCacheTest.kt` and run `./dev test`.

### Recipe D: Add a New Companion Preview Toggle or Preset
1. Add the state flag/value to `WidgetPreviewUiState` in `ui/WidgetPreviewScreen.kt` and render the control with a `Modifier.testTag(...)`.
2. Wire the callback and state field in `MainActivity.kt` (`refreshState()`), and include the new state variable in the stale-result guard inside `runOnUiThread { ... }` so fast toggles cannot overwrite newer UI state.
3. Add a Compose UI test in `WidgetPreviewScreenTest.kt` and run `./dev test`.
