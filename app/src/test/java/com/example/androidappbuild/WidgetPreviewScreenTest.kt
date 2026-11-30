package com.example.androidappbuild

import android.content.Context
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.androidappbuild.logo.LogoCacheStats
import com.example.androidappbuild.logo.ProviderLogoCache
import com.example.androidappbuild.network.CarrierIdentity
import com.example.androidappbuild.network.NetworkSnapshot
import com.example.androidappbuild.network.WifiChannelInfo
import com.example.androidappbuild.network.WifiLinkInfo
import com.example.androidappbuild.network.WifiLinkState
import com.example.androidappbuild.network.WifiStatus
import com.example.androidappbuild.ui.WidgetPreviewScreen
import com.example.androidappbuild.ui.WidgetPreviewUiState
import com.example.androidappbuild.ui.forCarrierPreview
import com.example.androidappbuild.ui.theme.AndroidAppbuildTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Robolectric Compose UI test verifying [WidgetPreviewScreen] renders carrier & multi-line Wi-Fi
 * overlays, cache diagnostics, and widget controls.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [37])
class WidgetPreviewScreenTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    @Config(qualifiers = "w400dp-h800dp")
    fun displaysCarrierNameWifiChannelCacheDiagnosticsAndControls() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val carrier = CarrierIdentity("T-Mobile", "310", "260", false, "US", mobileNetworkType = "IWLAN")
        val logoResult = ProviderLogoCache(context).getImmediate(carrier)

        val state = WidgetPreviewUiState(
            snapshot = NetworkSnapshot(
                carrier = carrier,
                wifi = WifiStatus(
                    connected = true,
                    ssid = "HomeWiFi",
                    frequencyMhz = 5745,
                    channelInfo = WifiChannelInfo(149, "5 GHz"),
                ),
            ),
            logoBitmap = logoResult.bitmap,
            logoCacheKey = logoResult.cacheKey,
            logoFromCache = logoResult.fromCache,
            logoSource = logoResult.source,
            cacheExpiresAtMs = logoResult.expiresAtMs,
            isFetchingRemoteLogo = false,
            cacheStats = LogoCacheStats(
                entryCount = 2,
                totalBytes = 128L * 1024,
                maxEntries = 50,
                maxBytes = 20L * 1024 * 1024,
            ),
            hasFineLocation = true,
            hasBackgroundLocation = true,
        )

        var randomClicks = 0
        composeTestRule.setContent {
            AndroidAppbuildTheme(dynamicColor = false) {
                WidgetPreviewScreen(
                    uiState = state,
                    presets = listOf(null, CarrierIdentity("T-Mobile"), CarrierIdentity("Verizon")),
                    onSelectPreset = {},
                    onPickRandomPreset = { randomClicks++ },
                    onToggleSimulateMlo = {},
                    onToggleGrayscaleIcon = {},
                    onToggleUseSimProviderIcon = {},
                    onRefresh = {},
                    onClearCache = {},
                    onPinWidget = {},
                    onRequestFineLocation = {},
                    onRequestBackgroundLocation = {},
                )
            }
        }

        composeTestRule.onNodeWithText("Square Transparent Widget Preview")
            .assertIsDisplayed()

        val previewSize = composeTestRule.onNodeWithTag("preview_widget_box")
            .assertIsDisplayed()
            .assertWidthIsEqualTo(180.dp)
            .assertHeightIsEqualTo(180.dp)
            .fetchSemanticsNode()
            .size
        assertEquals(previewSize.width, previewSize.height)
        composeTestRule.onNodeWithTag("preview_compact_widget_box")
            .assertIsDisplayed()
            .assertWidthIsEqualTo(90.dp)
            .assertHeightIsEqualTo(90.dp)
        composeTestRule.onNodeWithText("Preview size").assertDoesNotExist()

        composeTestRule.onNodeWithTag("preview_carrier_name")
            .assertIsDisplayed()
            .assertTextEquals("T-Mobile")
        composeTestRule.onNodeWithTag("preview_mobile_network_type")
            .assertIsDisplayed()
            .assertTextEquals("IWLAN")
        composeTestRule.onNodeWithTag("preview_wifi_info")
            .assertIsDisplayed()
            .assertTextEquals("HomeWiFi\n5 GHz: Ch 149")

        val inPreviewSettings = hasAnyAncestor(hasTestTag("preview_settings_card"))
        composeTestRule.onNode(hasText("Dark Wallpaper") and inPreviewSettings)
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNode(hasText("Dark") and inPreviewSettings).assertIsDisplayed()
        composeTestRule.onNodeWithTag("dark_wallpaper_switch").performClick()
        composeTestRule.onNode(hasText("Dark Wallpaper") and inPreviewSettings).assertIsDisplayed()
        composeTestRule.onNode(hasText("Light") and inPreviewSettings).assertIsDisplayed()
        composeTestRule.onNode(hasTestTag("simulate_mlo_switch") and inPreviewSettings)
            .performScrollTo()
            .assertIsDisplayed()
        // Scroll the page to the chips before interacting with their horizontal scroller.
        composeTestRule.onNodeWithText("Widget Settings").performScrollTo()
        val liveNode = composeTestRule.onNode(hasText("Live") and inPreviewSettings)
            .performScrollTo()
            .assertIsDisplayed()
        val randomNode = composeTestRule.onNodeWithText("Random")
            .performScrollTo()
            .assertIsDisplayed()
        val liveBounds = liveNode.fetchSemanticsNode().boundsInRoot
        val randomBounds = randomNode.fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Random chip should be positioned immediately to the right of Live chip",
            randomBounds.left >= liveBounds.right,
        )
        randomNode.performClick()
        assertEquals(1, randomClicks)
        composeTestRule.onNodeWithText("T-Mobile (310-260 · US)", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Procedural fallback", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("2 / 50 logos · 128 KB / 20 MB", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Wi-Fi Channel: Ch 149 · 5745 MHz (5 GHz)")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Add Widget to Home Screen")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Refresh")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Clear Logo Cache")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w300dp-h800dp")
    fun displaysMultiLinkMloOverlayAndAllowsSwitchingPreviewSizesOnNarrowScreens() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val carrier = CarrierIdentity("T-Mobile", "310", "260", false, "US")
        val logoResult = ProviderLogoCache(context).getImmediate(carrier)

        val state = WidgetPreviewUiState(
            snapshot = NetworkSnapshot(
                carrier = carrier,
                wifi = WifiStatus(
                    connected = true,
                    ssid = "HomeWiFi7",
                    frequencyMhz = 5180,
                    channelInfo = WifiChannelInfo(36, "5 GHz"),
                    mloLinks = listOf(
                        WifiLinkInfo(linkId = 0, channel = 36, band = "5 GHz", frequencyMhz = 5180, state = WifiLinkState.ACTIVE),
                        WifiLinkInfo(linkId = 1, channel = 37, band = "6 GHz", frequencyMhz = 6135, state = WifiLinkState.ACTIVE),
                        WifiLinkInfo(linkId = 2, channel = 6, band = "2.4 GHz", frequencyMhz = 2437, state = WifiLinkState.IDLE),
                    ),
                ),
            ),
            logoBitmap = logoResult.bitmap,
            logoCacheKey = logoResult.cacheKey,
            logoFromCache = logoResult.fromCache,
            logoSource = logoResult.source,
            cacheExpiresAtMs = logoResult.expiresAtMs,
            simulateMlo = false,
            hasFineLocation = true,
            hasBackgroundLocation = true,
        )

        var toggledValue: Boolean? = null
        val stateRestoration = StateRestorationTester(composeTestRule)
        stateRestoration.setContent {
            AndroidAppbuildTheme(dynamicColor = false) {
                WidgetPreviewScreen(
                    uiState = state,
                    presets = listOf(null, CarrierIdentity("T-Mobile")),
                    onSelectPreset = {},
                    onPickRandomPreset = {},
                    onToggleSimulateMlo = { toggledValue = it },
                    onToggleGrayscaleIcon = {},
                    onToggleUseSimProviderIcon = {},
                    onRefresh = {},
                    onClearCache = {},
                    onPinWidget = {},
                    onRequestFineLocation = {},
                    onRequestBackgroundLocation = {},
                )
            }
        }

        composeTestRule.onNodeWithTag("preview_wifi_info")
            .assertIsDisplayed()
            .assertTextEquals(
                "HomeWiFi7\n" +
                    "5 GHz: Ch 36\n" +
                    "6 GHz: Ch 37\n" +
                    "2.4 GHz: Ch 6 (idle)",
            )

        composeTestRule.onNodeWithText("Wi-Fi MLO Links (3):")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("  • Link 0: 5 GHz: Ch 36 [Active]")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("  • Link 1: 6 GHz: Ch 37 [Active]")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("  • Link 2: 2.4 GHz: Ch 6 (idle) [Idle]")
            .performScrollTo()
            .assertIsDisplayed()

        composeTestRule.onNodeWithTag("simulate_mlo_switch")
            .performScrollTo()
            .performClick()
        assertEquals(true, toggledValue)

        composeTestRule.onNodeWithTag("preview_compact_widget_box").assertDoesNotExist()
        val inPreviewSettings = hasAnyAncestor(hasTestTag("preview_settings_card"))
        composeTestRule.onNode(hasText("1×1") and inPreviewSettings)
            .performScrollTo()
            .performClick()
        composeTestRule.onNodeWithTag("preview_widget_box").assertDoesNotExist()
        composeTestRule.onNodeWithTag("preview_compact_widget_box")
            .performScrollTo()
            .assertIsDisplayed()
            .assertWidthIsEqualTo(90.dp)
            .assertHeightIsEqualTo(90.dp)
        composeTestRule.onNodeWithTag("preview_compact_wifi_info")
            .assertTextEquals("HomeWiFi7\n5G: Ch 36\n6G: Ch 37\n2.4G: Ch 6 (idle)")
        composeTestRule.onNodeWithTag("dark_wallpaper_switch").performScrollTo().performClick()
        stateRestoration.emulateSavedInstanceStateRestore()
        composeTestRule.onNodeWithTag("dark_wallpaper_switch").assertIsOff()
        composeTestRule.onNodeWithTag("preview_compact_widget_box").assertExists()
        composeTestRule.onNodeWithTag("preview_widget_box").assertDoesNotExist()

        composeTestRule.onNode(hasText("2×2") and inPreviewSettings)
            .performScrollTo()
            .performClick()
        composeTestRule.onNodeWithTag("preview_widget_box")
            .performScrollTo()
            .assertWidthIsEqualTo(180.dp)
    }

    @Test
    fun hidesCarrierOverlayInNoServiceMode() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val carrier = CarrierIdentity.noService()
        val logoResult = ProviderLogoCache(context).getImmediate(carrier)

        val state = WidgetPreviewUiState(
            snapshot = NetworkSnapshot(
                carrier = carrier,
                wifi = WifiStatus(
                    connected = true,
                    ssid = "HomeWiFi",
                    frequencyMhz = 5745,
                    channelInfo = WifiChannelInfo(149, "5 GHz"),
                ),
            ),
            logoBitmap = logoResult.bitmap,
            logoCacheKey = logoResult.cacheKey,
            logoFromCache = logoResult.fromCache,
            logoSource = logoResult.source,
            cacheExpiresAtMs = logoResult.expiresAtMs,
        )

        composeTestRule.setContent {
            AndroidAppbuildTheme(dynamicColor = false) {
                WidgetPreviewScreen(
                    uiState = state,
                    presets = listOf(null, carrier),
                    onSelectPreset = {},
                    onPickRandomPreset = {},
                    onToggleSimulateMlo = {},
                    onToggleGrayscaleIcon = {},
                    onToggleUseSimProviderIcon = {},
                    onRefresh = {},
                    onClearCache = {},
                    onPinWidget = {},
                    onRequestFineLocation = {},
                    onRequestBackgroundLocation = {},
                )
            }
        }

        composeTestRule.onNodeWithTag("preview_carrier_name").assertDoesNotExist()
        composeTestRule.onNodeWithTag("preview_wifi_info")
            .assertIsDisplayed()
            .assertTextEquals("HomeWiFi\n5 GHz: Ch 149")
        composeTestRule.onNodeWithText("Mobile Provider: No Service")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun hidesCarrierOverlayInAirplaneMode() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val carrier = CarrierIdentity.airplaneMode()
        val logoResult = ProviderLogoCache(context).getImmediate(carrier)

        val state = WidgetPreviewUiState(
            snapshot = NetworkSnapshot(
                carrier = carrier,
                wifi = WifiStatus(connected = false),
            ),
            logoBitmap = logoResult.bitmap,
            logoCacheKey = logoResult.cacheKey,
            logoFromCache = logoResult.fromCache,
            logoSource = logoResult.source,
            cacheExpiresAtMs = logoResult.expiresAtMs,
        )

        composeTestRule.setContent {
            AndroidAppbuildTheme(dynamicColor = false) {
                WidgetPreviewScreen(
                    uiState = state,
                    presets = listOf(null, carrier),
                    onSelectPreset = {},
                    onPickRandomPreset = {},
                    onToggleSimulateMlo = {},
                    onToggleGrayscaleIcon = {},
                    onToggleUseSimProviderIcon = {},
                    onRefresh = {},
                    onClearCache = {},
                    onPinWidget = {},
                    onRequestFineLocation = {},
                    onRequestBackgroundLocation = {},
                )
            }
        }

        composeTestRule.onNodeWithTag("preview_carrier_name").assertDoesNotExist()
        composeTestRule.onNodeWithTag("preview_wifi_info").assertDoesNotExist()
        composeTestRule.onNodeWithText("Mobile Provider: Airplane Mode")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun rendersWidgetSettingsSwitchesAndInvokesCallbacks() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val carrier = CarrierIdentity("AT&T", "310", "410", false, "US")
        val simCarrier = CarrierIdentity("Google Fi", "310", "260", false, "US")
        val logoResult = ProviderLogoCache(context).getImmediate(carrier)
        val live = NetworkSnapshot(
            carrier = CarrierIdentity("T-Mobile", mobileNetworkType = "IWLAN"),
            wifi = WifiStatus(connected = false),
            simCarrier = simCarrier,
        )
        val preset = live.forCarrierPreview(carrier)
        assertEquals("IWLAN", live.forCarrierPreview(null).carrier.mobileNetworkType)
        assertEquals("5G", preset.carrier.mobileNetworkType)
        assertEquals(carrier.displayName, preset.iconCarrier(useSimProvider = false).displayName)
        assertEquals(simCarrier, preset.iconCarrier(useSimProvider = true))
        assertEquals(preset.carrier, preset.copy(simCarrier = null).iconCarrier(useSimProvider = true))
        val noService = live.forCarrierPreview(CarrierIdentity.noService())
        assertNull(noService.carrier.mobileNetworkType)
        assertEquals(noService.carrier, noService.iconCarrier(useSimProvider = true))

        val state = WidgetPreviewUiState(
            snapshot = preset,
            logoBitmap = logoResult.bitmap,
            logoCacheKey = logoResult.cacheKey,
            logoFromCache = logoResult.fromCache,
            logoSource = logoResult.source,
            cacheExpiresAtMs = logoResult.expiresAtMs,
            isGrayscaleIcon = false,
            useSimProviderForIcon = false,
            selectedPreset = carrier,
        )

        var grayscaleToggled: Boolean? = null
        var simProviderToggled: Boolean? = null

        composeTestRule.setContent {
            AndroidAppbuildTheme(dynamicColor = false) {
                WidgetPreviewScreen(
                    uiState = state,
                    presets = listOf(null, carrier),
                    onSelectPreset = {},
                    onPickRandomPreset = {},
                    onToggleSimulateMlo = {},
                    onToggleGrayscaleIcon = { grayscaleToggled = it },
                    onToggleUseSimProviderIcon = { simProviderToggled = it },
                    onRefresh = {},
                    onClearCache = {},
                    onPinWidget = {},
                    onRequestFineLocation = {},
                    onRequestBackgroundLocation = {},
                )
            }
        }

        composeTestRule.onNodeWithTag("preview_mobile_network_type").assertTextEquals("5G")
        composeTestRule.onNodeWithText("Widget Settings")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Greyscale Network Icon")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Full color")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Use SIM Provider for Icon")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Showing current cell network icon")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("SIM Provider: Google Fi (310-260 · US)")
            .performScrollTo()
            .assertIsDisplayed()

        composeTestRule.onNodeWithTag("grayscale_icon_switch")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(true, grayscaleToggled)

        composeTestRule.onNodeWithTag("sim_provider_icon_switch")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(true, simProviderToggled)
    }
}
