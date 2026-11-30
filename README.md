# CarrierWidget — Containerized Modern Android App

Transparent Home Screen Widget app built inside Docker containers, targeting **`aarch64` (`arm64-v8a`) Pixel 11** (**`minSdk = 37`**, Android 17+) while building and testing on **`x86_64`**.

> **Engineering & Agent Onboarding Guide:** See **[ARCHITECTURE.md](ARCHITECTURE.md)** for the full package map, subsystem data flows, `./dev` command reference, debugging playbook, and feature recipes.

- **Square `1×1 – 2×2` Transparent Widget (`CarrierWidgetProvider`)**:
  - **Network-triggered refresh** uses Wi-Fi, cellular, and default-network callbacks alongside carrier broadcasts. The first event sets a 3-second minimum delay and an 8-second requested deadline. Later events keep that window and can queue one follow-up while a refresh runs. A separate job watches the Airplane Mode setting. Tap-to-refresh and widget resize still update immediately.
  - **Recovery after process death** uses a one-shot maintenance job while a widget is installed, with a 60-second minimum delay and a 120-second requested deadline. Android may defer it during idle or when the app hits a job quota. It restores the listeners and reads current network state even while offline. When the network snapshot is unchanged, the job skips the redraw and still checks whether the carrier logo is due for renewal.
  - **Scalable `1×1` – `2×2` footprint (`40dp × 40dp` `minResizeWidth`/`minResizeHeight`, `110dp × 110dp` default size)**: Renders with a transparent root background (`@android:color/transparent`) and resizable `2×2` target cells (`targetCellWidth="2"`, `targetCellHeight="2"`), automatically scaling overlay text down (`13sp` / `11sp`) when resized to compact `1×1` bounds.
  - **Square carrier logos and status backdrops** render immediately from cache or use a translucent emblem generated from the carrier name. The widget and live preview share a separate, network-constrained download job. It matches complete brand words and accepts spelling variants such as T-Mobile and TMobile. Every downloaded image must pass the aspect ratio check (`<= 1.45`).
    1. **Wikidata** square emblems (`P8972` small/square logo or near-square `P154` logo via **Wikimedia Commons** `imageinfo`), rejecting wide horizontal wordmarks,
    2. **iTunes Search API** official carrier `512×512` square app icon (with country-scoped lookup and translucent `22%` squircle corner masking for full-bleed opaque icons in `ProviderLogoRenderer`),
    3. **Wikimedia Commons** square icon search (`list=search&srnamespace=6`, `aspectRatio <= 1.35`),
    4. **Generated emblem** remains visible if no matching square image is available.
    - When cellular service is unavailable or Airplane Mode is enabled, displays a dedicated translucent **No Service** (circle + slash) or **Airplane Mode** backdrop icon without triggering remote logo fetches, and hides the carrier text overlay.
  - **Physical cellular network operator resolution** uses the active data subscription’s registered MCC/MNC to look up the carrier in the worldwide AOSP carrier directory. The app downloads it in the background and checks for updates weekly during normal refreshes. It uses Android’s reported network name while the directory is unavailable, expired, or missing the operator. [AOSP carrier directory](https://android.googlesource.com/platform/packages/providers/TelephonyProvider/+/refs/heads/main/assets/latest_carrier_id/carrier_list.textpb)
  - **Persistent TTL/LRU cache (`filesDir/provider_logos/`)** stores translucent (`alpha = 72`, ~28% opacity) **`360×360`** PNGs and metadata across restarts. The cache groups logos by brand and market. It rechecks retrieved logos after 30 days, retries a lookup with no match after 24 hours, and backs off after a network error for five minutes. The disk cache holds up to 50 entries / 20 MB.
  - **Centered network overlay** uses upright bold for the mobile provider name and Wi-Fi SSID at the same size (`16sp` in `2×2`, `13sp` in `1×1`). The mobile data network type, such as 5G, LTE, or IWLAN, sits below the carrier name in the same upright regular style as the Wi-Fi band and channel details. The widget hides the mobile line when Android reports an unknown type or the carrier name is hidden.
  - **Wi-Fi 7 Multi-Link Operation (MLO) support** displays the SSID followed by the band and channel of each active or idle link. With three or more links, the link details scale to `12.5sp` in `2×2` and `10sp` in `1×1`. The Wi-Fi overlay supports up to five lines.
  - **Long-press Widget Settings (`reconfigurable|configuration_optional`)**: Long-pressing the home screen widget exposes a launcher **Settings** action (`android:configure=".MainActivity"`) to open the companion screen without blocking initial widget placement. Two persistent widget toggles (`WidgetPreferences`) update the home screen widget immediately:
    - **Greyscale Network Icon**: Switches the translucent carrier backdrop between full color and translucent greyscale.
    - **Use SIM Provider for Icon**: Chooses whether the backdrop icon reflects the SIM provider (`simCarrier`) or the currently registered physical cellular network (while the carrier text overlay continues to show the physical network).
- **Companion Preview & Setup (`MainActivity`)**:
  - Live `1×1` and `2×2` previews appear side by side when they fit. The **Preview Settings** card offers a size selector on narrower screens, a light/dark wallpaper switch, a **Simulate MLO** switch, and **Live**, **Random**, and carrier presets. The page also includes network and cache diagnostics, Wi-Fi location permissions, and one-tap **Add Widget to Home Screen**.
- **Zero host tools needed:** JDK 21, the Gradle wrapper, Android SDK, `adb`, and the KVM emulator all run inside containers with host bind mounts under `container-data/`.

## Quick Start

```bash
# 1. Build the android-dev container and initialize the Gradle wrapper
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
2. Pair once (RSA key is saved in `container-data/android`):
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

## Bind-Mounted Storage Layout (`container-data/`)

| Host Directory | Container Path | Purpose |
| :--- | :--- | :--- |
| `container-data/gradle` | `android-dev:/home/dev/.gradle` | Gradle wrapper & Maven dependency cache |
| `container-data/android` | `android-dev:/home/dev/.android` & `android-emulator:/home/emu/.android` | ADB keys & emulator authorization |
| `container-data/emulator-avd` | `android-emulator:/home/emu/avd` | Emulator AVD disk & snapshots |
| `container-data/gradle-project-cache` | `/workspace/container-data/gradle-project-cache` | Gradle project cache |
| `container-data/kotlin-project-cache` | `/workspace/container-data/kotlin-project-cache` | Kotlin project cache |

`./dev` moves legacy Docker state to `container-data/` on first use when the new path is free. This preserves the signing key and emulator data.
