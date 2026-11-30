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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.androidappbuild.R
import com.example.androidappbuild.logo.LogoCacheStats
import com.example.androidappbuild.logo.LogoSource
import com.example.androidappbuild.network.CarrierIdentity
import com.example.androidappbuild.network.CellularRegistration
import com.example.androidappbuild.network.NetworkSnapshot
import com.example.androidappbuild.network.WifiLinkState
import com.example.androidappbuild.network.displayLabel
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
    val networkType = if (preset.hasCarrierName) "5G" else null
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
                text = stringResource(R.string.app_name),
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
                        text = stringResource(R.string.widget_settings),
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
                                text = stringResource(R.string.widget_grayscale_icon),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = stringResource(
                                    if (uiState.isGrayscaleIcon) {
                                        R.string.widget_grayscale_translucent
                                    } else {
                                        R.string.widget_grayscale_full_color
                                    },
                                ),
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
                                text = stringResource(R.string.widget_use_sim_icon),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = stringResource(
                                    if (uiState.useSimProviderForIcon) {
                                        R.string.widget_showing_sim_icon
                                    } else {
                                        R.string.widget_showing_network_icon
                                    },
                                ),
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
                        text = stringResource(R.string.status_cache_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(stringResource(R.string.status_mobile_provider, formatCarrierStatus(uiState.snapshot.carrier)))
                    uiState.snapshot.simCarrier?.let { sim ->
                        Text(stringResource(R.string.status_sim_provider, formatCarrierStatus(sim)))
                    }
                    Text(stringResource(R.string.status_logo_source, formatLogoSourceStatus(uiState)))
                    Text(
                        stringResource(
                            R.string.status_cache_expiry,
                            formatCacheExpiry(
                                source = uiState.logoSource,
                                expiresAtMs = uiState.cacheExpiresAtMs,
                                isFetchingRemoteLogo = uiState.isFetchingRemoteLogo,
                            ),
                        ),
                    )
                    val stats = uiState.cacheStats
                    Text(
                        stringResource(
                            R.string.status_disk_cache,
                            stats.entryCount,
                            stats.maxEntries,
                            stats.totalBytes / 1024,
                            stats.maxBytes / (1024 * 1024),
                        ),
                    )
                    val wifi = uiState.snapshot.wifi
                    if (wifi.connected) {
                        Text(
                            stringResource(
                                R.string.status_wifi_ssid,
                                wifi.ssid ?: stringResource(R.string.status_wifi_ssid_redacted),
                            ),
                        )
                        val chText = when {
                            wifi.channelInfo != null && wifi.frequencyMhz != null -> stringResource(
                                R.string.status_wifi_channel_and_frequency,
                                wifi.channelInfo.channel,
                                wifi.frequencyMhz,
                                wifi.channelInfo.band,
                            )
                            wifi.channelInfo != null -> stringResource(
                                R.string.status_wifi_channel_without_frequency,
                                wifi.channelInfo.channel,
                                wifi.channelInfo.band,
                            )
                            wifi.frequencyMhz != null -> stringResource(R.string.status_wifi_frequency, wifi.frequencyMhz)
                            else -> stringResource(R.string.status_unknown)
                        }
                        Text(stringResource(R.string.status_wifi_channel, chText))
                        if (wifi.isMlo) {
                            val context = LocalContext.current
                            val links = wifi.displayMloLinks
                            Text(stringResource(R.string.status_wifi_mlo_links, links.size))
                            links.forEachIndexed { idx, link ->
                                val stateLabel = stringResource(
                                    when (link.state) {
                                        WifiLinkState.ACTIVE -> R.string.status_wifi_mlo_active
                                        WifiLinkState.IDLE -> R.string.status_wifi_mlo_idle
                                        WifiLinkState.UNASSOCIATED -> R.string.status_wifi_mlo_unassociated
                                        WifiLinkState.UNKNOWN -> R.string.status_unknown
                                    },
                                )
                                Text(
                                    stringResource(
                                        R.string.status_wifi_mlo_link,
                                        link.linkId ?: idx,
                                        link.formatLine(context),
                                        stateLabel,
                                    ),
                                )
                            }
                        }
                    } else {
                        Text(stringResource(R.string.status_wifi_disconnected))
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
                        text = stringResource(R.string.wifi_permissions_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(R.string.wifi_permissions_explanation),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!uiState.hasFineLocation) {
                            Button(onClick = onRequestFineLocation) {
                                Text(stringResource(R.string.wifi_grant_location))
                            }
                        } else if (!uiState.hasBackgroundLocation) {
                            Button(onClick = onRequestBackgroundLocation) {
                                Text(stringResource(R.string.wifi_allow_background))
                            }
                        } else {
                            Text(
                                text = stringResource(R.string.wifi_permissions_granted),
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
                    Text(stringResource(R.string.widget_add_home))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onRefresh,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.widget_refresh))
                    }
                    OutlinedButton(
                        onClick = onClearCache,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.widget_clear_cache))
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
    var darkWallpaper by rememberSaveable { mutableStateOf(true) }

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
                    text = stringResource(R.string.preview_title),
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
                        text = stringResource(R.string.preview_settings),
                        style = MaterialTheme.typography.titleMedium,
                    )

                    if (!showBothPreviews) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(stringResource(R.string.preview_size), style = MaterialTheme.typography.bodyLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = compactPreview,
                                    onClick = { compactPreview = true },
                                    label = { Text(stringResource(R.string.preview_size_compact)) },
                                )
                                FilterChip(
                                    selected = !compactPreview,
                                    onClick = { compactPreview = false },
                                    label = { Text(stringResource(R.string.preview_size_standard)) },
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
                            Text(stringResource(R.string.preview_dark_wallpaper), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = stringResource(
                                    if (darkWallpaper) R.string.preview_wallpaper_dark else R.string.preview_wallpaper_light,
                                ),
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
                            text = stringResource(R.string.preview_simulate_mlo),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Switch(
                            checked = uiState.simulateMlo,
                            onCheckedChange = onToggleSimulateMlo,
                            modifier = Modifier.testTag("simulate_mlo_switch"),
                        )
                    }

                    Text(
                        text = stringResource(R.string.preview_preset_title),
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
                            label = { Text(stringResource(R.string.preview_preset_live)) },
                        )
                        FilterChip(
                            selected = uiState.isRandomSelection,
                            onClick = onPickRandomPreset,
                            label = { Text(stringResource(R.string.preview_preset_random)) },
                        )
                        presets.filterNotNull().forEach { preset ->
                            FilterChip(
                                selected = !uiState.isRandomSelection && uiState.selectedPreset == preset,
                                onClick = { onSelectPreset(preset) },
                                label = { Text(preset.displayLabel(LocalContext.current)) },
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
                contentDescription = stringResource(R.string.preview_logo_description),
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
                val showCarrierName = snapshot.carrier.hasCarrierName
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
                val wifiOverlay = wifi.formatOverlayText(LocalContext.current, compact = compact)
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
            text = if (compact) stringResource(R.string.preview_size_compact) else stringResource(R.string.preview_size_standard),
            style = MaterialTheme.typography.labelMedium,
            color = labelColor,
        )
    }
}

@Composable
private fun formatCarrierStatus(carrier: CarrierIdentity): String {
    val displayLabel = carrier.displayLabel(LocalContext.current)
    if (!carrier.hasCarrierName) return displayLabel
    val roaming = stringResource(R.string.carrier_roaming)
    val registrationUnknown = stringResource(R.string.carrier_registration_unknown)
    val tags = buildList {
        carrier.formattedMccMnc?.let { add(it) }
        carrier.countryIso?.takeIf { it.isNotBlank() }?.let { add(it) }
        if (carrier.isRoaming) add(roaming)
        if (carrier.registration == CellularRegistration.UNKNOWN) add(registrationUnknown)
    }
    return if (tags.isEmpty()) {
        displayLabel
    } else {
        stringResource(R.string.carrier_name_with_details, displayLabel, tags.joinToString(" · "))
    }
}

@Composable
private fun formatLogoSourceStatus(uiState: WidgetPreviewUiState): String {
    val origin = stringResource(
        when (uiState.logoSource) {
            LogoSource.REMOTE -> R.string.logo_source_remote
            LogoSource.PROCEDURAL, LogoSource.PROCEDURAL_NOT_FOUND -> R.string.logo_source_procedural
        },
    )
    val cacheState = stringResource(
        if (uiState.logoFromCache) R.string.logo_cache_hit else R.string.logo_cache_generated,
    )
    return stringResource(
        if (uiState.isFetchingRemoteLogo) R.string.logo_status_summary_fetching else R.string.logo_status_summary,
        origin,
        cacheState,
        uiState.logoCacheKey,
    )
}

@Composable
private fun formatCacheExpiry(
    source: LogoSource,
    expiresAtMs: Long,
    isFetchingRemoteLogo: Boolean,
    nowMs: Long = System.currentTimeMillis(),
): String {
    if (isFetchingRemoteLogo) {
        return stringResource(R.string.logo_fetch_pending)
    }
    val remainingMs = (expiresAtMs - nowMs).coerceAtLeast(0L)
    val duration = formatRemainingDuration(remainingMs)
    return when (source) {
        LogoSource.REMOTE -> if (remainingMs == 0L) {
            stringResource(R.string.logo_cache_expired)
        } else {
            stringResource(R.string.logo_cache_expires_in, duration)
        }
        LogoSource.PROCEDURAL_NOT_FOUND -> if (remainingMs == 0L) {
            stringResource(R.string.logo_retry_ready)
        } else {
            stringResource(R.string.logo_retries_in, duration)
        }
        LogoSource.PROCEDURAL -> stringResource(R.string.logo_fetch_pending)
    }
}

@Composable
private fun formatRemainingDuration(remainingMs: Long): String = when {
    remainingMs > DAY_MS -> stringResource(R.string.duration_days_compact, (remainingMs + DAY_MS - 1L) / DAY_MS)
    remainingMs >= HOUR_MS -> stringResource(R.string.duration_hours_compact, (remainingMs + HOUR_MS - 1L) / HOUR_MS)
    remainingMs >= MINUTE_MS -> stringResource(R.string.duration_minutes_compact, (remainingMs + MINUTE_MS - 1L) / MINUTE_MS)
    else -> stringResource(R.string.duration_under_minute)
}
