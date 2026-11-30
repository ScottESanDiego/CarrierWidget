package com.example.androidappbuild.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.androidappbuild.logo.LogoCacheStats
import com.example.androidappbuild.logo.LogoSource
import com.example.androidappbuild.network.CarrierIdentity
import com.example.androidappbuild.network.NetworkSnapshot
import com.example.androidappbuild.network.WifiLinkState
import com.example.androidappbuild.widget.widgetOverlayTextSizes

/**
 * Companion UI state backing the live transparent widget preview and permissions panel.
 */
data class WidgetPreviewUiState(
    val snapshot: NetworkSnapshot,
    val logoBitmap: Bitmap,
    val logoCacheKey: String,
    val logoFromCache: Boolean,
    val logoSource: LogoSource,
    val cacheExpiresAtMs: Long,
    val isFetchingRemoteLogo: Boolean = false,
    val cacheStats: LogoCacheStats = LogoCacheStats(0, 0L, 50, 20L * 1024 * 1024),
    val selectedPreset: CarrierIdentity? = null,
    val isRandomSelection: Boolean = false,
    val simulateMlo: Boolean = false,
    val isGrayscaleIcon: Boolean = false,
    val useSimProviderForIcon: Boolean = false,
    val hasFineLocation: Boolean = false,
    val hasBackgroundLocation: Boolean = false,
    val statusMessage: String? = null,
)

internal fun NetworkSnapshot.forCarrierPreview(preset: CarrierIdentity?): NetworkSnapshot {
    if (preset == null) return this
    val networkType = if (preset.hasCellularService && !preset.isAirplaneMode) "5G" else null
    return copy(carrier = preset.copy(mobileNetworkType = networkType))
}

/**
 * Companion setup & live preview screen demonstrating the transparent Carrier & Wi-Fi widget.
 */
@Composable
fun WidgetPreviewScreen(
    uiState: WidgetPreviewUiState,
    presets: List<CarrierIdentity?>,
    onSelectPreset: (CarrierIdentity?) -> Unit,
    onPickRandomPreset: () -> Unit,
    onToggleSimulateMlo: (Boolean) -> Unit,
    onToggleGrayscaleIcon: (Boolean) -> Unit = {},
    onToggleUseSimProviderIcon: (Boolean) -> Unit = {},
    onRefresh: () -> Unit,
    onClearCache: () -> Unit,
    onPinWidget: () -> Unit,
    onRequestFineLocation: () -> Unit,
    onRequestBackgroundLocation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(modifier = modifier.fillMaxSize()) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Carrier Widget",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )

            WidgetPreviews(
                uiState = uiState,
                presets = presets,
                onSelectPreset = onSelectPreset,
                onPickRandomPreset = onPickRandomPreset,
                onToggleSimulateMlo = onToggleSimulateMlo,
            )

            // Widget icon settings (persisted and applied to home screen widget)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Widget Settings",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "Greyscale Network Icon",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = if (uiState.isGrayscaleIcon) "Translucent greyscale" else "Full color",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = uiState.isGrayscaleIcon,
                            onCheckedChange = onToggleGrayscaleIcon,
                            modifier = Modifier.testTag("grayscale_icon_switch"),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "Use SIM Provider for Icon",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = if (uiState.useSimProviderForIcon) {
                                    "Showing SIM provider icon"
                                } else {
                                    "Showing current cell network icon"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = uiState.useSimProviderForIcon,
                            onCheckedChange = onToggleUseSimProviderIcon,
                            modifier = Modifier.testTag("sim_provider_icon_switch"),
                        )
                    }
                }
            }

            // Detected network & cache diagnostics
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Status & Logo Cache",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text("Mobile Provider: ${formatCarrierStatus(uiState.snapshot.carrier)}")
                    uiState.snapshot.simCarrier?.let { sim ->
                        Text("SIM Provider: ${formatCarrierStatus(sim)}")
                    }
                    Text("Logo Source: ${formatLogoSourceStatus(uiState)}")
                    Text(
                        "Cache Expiry: ${
                            formatCacheExpiry(
                                source = uiState.logoSource,
                                expiresAtMs = uiState.cacheExpiresAtMs,
                                isFetchingRemoteLogo = uiState.isFetchingRemoteLogo,
                            )
                        }",
                    )
                    val stats = uiState.cacheStats
                    Text(
                        "Disk Cache: ${stats.entryCount} / ${stats.maxEntries} logos · " +
                            "${stats.totalBytes / 1024} KB / ${stats.maxBytes / (1024 * 1024)} MB",
                    )
                    val wifi = uiState.snapshot.wifi
                    if (wifi.connected) {
                        Text("Wi-Fi SSID: ${wifi.ssid ?: "<redacted — grant location>"}")
                        val chText = when {
                            wifi.channelInfo != null && wifi.frequencyMhz != null ->
                                "Ch ${wifi.channelInfo.channel} · ${wifi.frequencyMhz} MHz (${wifi.channelInfo.band})"
                            wifi.channelInfo != null ->
                                "Ch ${wifi.channelInfo.channel} (${wifi.channelInfo.band})"
                            wifi.frequencyMhz != null ->
                                "${wifi.frequencyMhz} MHz"
                            else -> "Unknown"
                        }
                        Text("Wi-Fi Channel: $chText")
                        if (wifi.isMlo) {
                            val links = wifi.displayMloLinks
                            Text("Wi-Fi MLO Links (${links.size}):")
                            links.forEachIndexed { idx, link ->
                                val stateLabel = when (link.state) {
                                    WifiLinkState.ACTIVE -> "Active"
                                    WifiLinkState.IDLE -> "Idle"
                                    else -> link.state.name
                                }
                                Text("  • Link ${link.linkId ?: idx}: ${link.formatLine()} [$stateLabel]")
                            }
                        }
                    } else {
                        Text("Wi-Fi: Disconnected")
                    }
                }
            }

            // Location permissions needed on Android 10–17 for Wi-Fi SSID & frequency
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Wi-Fi SSID Permissions",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "Android requires Fine + Background Location so home screen widgets can read the active Wi-Fi SSID and channel.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!uiState.hasFineLocation) {
                            Button(onClick = onRequestFineLocation) {
                                Text("Grant Location")
                            }
                        } else if (!uiState.hasBackgroundLocation) {
                            Button(onClick = onRequestBackgroundLocation) {
                                Text("Allow Background")
                            }
                        } else {
                            Text(
                                text = "Location permissions granted",
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }

            // Widget actions
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onPinWidget,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Add Widget to Home Screen")
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onRefresh,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Refresh")
                    }
                    OutlinedButton(
                        onClick = onClearCache,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Clear Logo Cache")
                    }
                }
            }

            if (uiState.statusMessage != null) {
                Text(
                    text = uiState.statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

private const val MINUTE_MS = 60L * 1000L
private const val HOUR_MS = 60L * MINUTE_MS
private const val DAY_MS = 24L * HOUR_MS

private val compactPreviewSize = 90.dp
private val standardPreviewSize = 180.dp
private val previewGap = 12.dp
private val previewPadding = 8.dp

@Composable
private fun WidgetPreviews(
    uiState: WidgetPreviewUiState,
    presets: List<CarrierIdentity?>,
    onSelectPreset: (CarrierIdentity?) -> Unit,
    onPickRandomPreset: () -> Unit,
    onToggleSimulateMlo: (Boolean) -> Unit,
) {
    var darkWallpaper by remember { mutableStateOf(true) }

    val wallpaperBrush = if (darkWallpaper) {
        Brush.linearGradient(listOf(Color(0xFF101828), Color(0xFF1E293B), Color(0xFF0F172A)))
    } else {
        Brush.linearGradient(listOf(Color(0xFF93C5FD), Color(0xFFDDD6FE), Color(0xFFFDE68A)))
    }

    var compactPreview by rememberSaveable { mutableStateOf(false) }
    val labelColor = if (darkWallpaper) Color.White else Color(0xFF101828)
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val showBothPreviews = maxWidth >= compactPreviewSize + standardPreviewSize + previewGap + previewPadding * 2
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Square Transparent Widget Preview",
                    style = MaterialTheme.typography.titleMedium,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(wallpaperBrush)
                        .padding(horizontal = previewPadding),
                    horizontalArrangement = Arrangement.spacedBy(previewGap, Alignment.CenterHorizontally),
                    verticalAlignment = if (showBothPreviews) Alignment.Bottom else Alignment.CenterVertically,
                ) {
                    if (showBothPreviews || compactPreview) {
                        WidgetPreviewTile(uiState.snapshot, uiState.logoBitmap, compact = true, labelColor = labelColor)
                    }
                    if (showBothPreviews || !compactPreview) {
                        WidgetPreviewTile(uiState.snapshot, uiState.logoBitmap, compact = false, labelColor = labelColor)
                    }
                }
            }
            Card(modifier = Modifier.fillMaxWidth().testTag("preview_settings_card")) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Preview Settings",
                        style = MaterialTheme.typography.titleMedium,
                    )

                    if (!showBothPreviews) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Preview size", style = MaterialTheme.typography.bodyLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = compactPreview,
                                    onClick = { compactPreview = true },
                                    label = { Text("1×1") },
                                )
                                FilterChip(
                                    selected = !compactPreview,
                                    onClick = { compactPreview = false },
                                    label = { Text("2×2") },
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f).padding(end = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text("Dark Wallpaper", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = if (darkWallpaper) "Dark" else "Light",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = darkWallpaper,
                            onCheckedChange = { darkWallpaper = it },
                            modifier = Modifier.testTag("dark_wallpaper_switch"),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Simulate MLO",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Switch(
                            checked = uiState.simulateMlo,
                            onCheckedChange = onToggleSimulateMlo,
                            modifier = Modifier.testTag("simulate_mlo_switch"),
                        )
                    }

                    Text(
                        text = "Preview Carrier Logo",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = uiState.selectedPreset == null && !uiState.isRandomSelection,
                            onClick = { onSelectPreset(null) },
                            label = { Text("Live") },
                        )
                        FilterChip(
                            selected = uiState.isRandomSelection,
                            onClick = onPickRandomPreset,
                            label = { Text("Random") },
                        )
                        presets.filterNotNull().forEach { preset ->
                            FilterChip(
                                selected = !uiState.isRandomSelection && uiState.selectedPreset == preset,
                                onClick = { onSelectPreset(preset) },
                                label = { Text(preset.displayName) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetPreviewTile(
    snapshot: NetworkSnapshot,
    logoBitmap: Bitmap,
    compact: Boolean,
    labelColor: Color,
) {
    val tagPrefix = if (compact) "preview_compact" else "preview"
    Column(
        modifier = Modifier.padding(bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(if (compact) compactPreviewSize else standardPreviewSize)
                .testTag("${tagPrefix}_widget_box")
                .background(Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap = logoBitmap.asImageBitmap(),
                contentDescription = "Translucent provider logo",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(horizontal = 8.dp),
            ) {
                val wifi = snapshot.wifi
                val (nameSizeSp, detailSizeSp) = widgetOverlayTextSizes(compact, wifi.displayMloLinks.size)
                val nameTextSize = nameSizeSp.sp
                val showCarrierName = snapshot.carrier.hasCellularService &&
                    !snapshot.carrier.isAirplaneMode
                val networkDetailStyle = MaterialTheme.typography.bodySmall.copy(
                    fontSize = detailSizeSp.sp,
                    fontWeight = FontWeight.Normal,
                    lineHeight = (detailSizeSp + 3f).sp,
                    shadow = Shadow(
                        color = Color(0xDD000000),
                        offset = Offset(0f, 1.5f),
                        blurRadius = 5f,
                    ),
                )
                if (showCarrierName) {
                    Text(
                        text = snapshot.carrier.displayName,
                        modifier = Modifier.testTag("${tagPrefix}_carrier_name"),
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = nameTextSize,
                            fontWeight = FontWeight.Bold,
                            lineHeight = (nameSizeSp + 3f).sp,
                            shadow = Shadow(
                                color = Color(0xDD000000),
                                offset = Offset(0f, 2f),
                                blurRadius = 6f,
                            ),
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    snapshot.carrier.mobileNetworkType?.let { networkType ->
                        Text(
                            text = networkType,
                            modifier = Modifier.testTag("${tagPrefix}_mobile_network_type"),
                            color = Color(0xF0FFFFFF),
                            style = networkDetailStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                val wifiOverlay = wifi.formatOverlayText(compact = compact)
                if (wifiOverlay != null) {
                    if (showCarrierName) {
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                    Text(
                        text = buildAnnotatedString {
                            append(wifiOverlay)
                            val ssid = wifi.ssid
                            if (!ssid.isNullOrEmpty()) {
                                addStyle(
                                    SpanStyle(fontSize = nameTextSize, fontWeight = FontWeight.Bold),
                                    start = 0,
                                    end = ssid.length,
                                )
                            }
                        },
                        modifier = Modifier.testTag("${tagPrefix}_wifi_info"),
                        color = Color(0xF0FFFFFF),
                        style = networkDetailStyle,
                        maxLines = 5,
                        softWrap = true,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        Text(
            text = if (compact) "1×1" else "2×2",
            style = MaterialTheme.typography.labelMedium,
            color = labelColor,
        )
    }
}

private fun formatCarrierStatus(carrier: CarrierIdentity): String {
    if (carrier.isAirplaneMode) return "Airplane Mode"
    if (!carrier.hasCellularService) return "No Service"
    val tags = buildList {
        carrier.formattedMccMnc?.let { add(it) }
        carrier.countryIso?.takeIf { it.isNotBlank() }?.let { add(it) }
        if (carrier.isRoaming) add("Roaming")
    }
    return if (tags.isEmpty()) {
        carrier.displayName
    } else {
        "${carrier.displayName} (${tags.joinToString(" · ")})"
    }
}

private fun formatLogoSourceStatus(uiState: WidgetPreviewUiState): String {
    val origin = when (uiState.logoSource) {
        LogoSource.REMOTE -> "Official logo"
        LogoSource.PROCEDURAL, LogoSource.PROCEDURAL_NOT_FOUND -> "Procedural fallback"
    }
    val cacheState = if (uiState.logoFromCache) "Cache hit" else "Generated"
    val fetchingSuffix = if (uiState.isFetchingRemoteLogo) " · Fetching official logo..." else ""
    return "$origin · $cacheState$fetchingSuffix (${uiState.logoCacheKey})"
}

private fun formatCacheExpiry(
    source: LogoSource,
    expiresAtMs: Long,
    isFetchingRemoteLogo: Boolean,
    nowMs: Long = System.currentTimeMillis(),
): String {
    if (isFetchingRemoteLogo) {
        return "Pending online fetch"
    }
    val remainingMs = (expiresAtMs - nowMs).coerceAtLeast(0L)
    val duration = formatRemainingDuration(remainingMs)
    return when (source) {
        LogoSource.REMOTE -> if (remainingMs == 0L) "Expired" else "Expires in $duration"
        LogoSource.PROCEDURAL_NOT_FOUND -> if (remainingMs == 0L) "Ready to retry" else "Retries in $duration"
        LogoSource.PROCEDURAL -> "Pending online fetch"
    }
}

private fun formatRemainingDuration(remainingMs: Long): String = when {
    remainingMs > DAY_MS -> "${(remainingMs + DAY_MS - 1L) / DAY_MS}d"
    remainingMs >= HOUR_MS -> "${(remainingMs + HOUR_MS - 1L) / HOUR_MS}h"
    remainingMs >= MINUTE_MS -> "${(remainingMs + MINUTE_MS - 1L) / MINUTE_MS}m"
    else -> "<1m"
}
