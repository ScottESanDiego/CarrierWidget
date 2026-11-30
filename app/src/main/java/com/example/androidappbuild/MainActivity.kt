package com.example.androidappbuild

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.example.androidappbuild.logo.LogoFetchResult
import com.example.androidappbuild.logo.ProviderLogoCache
import com.example.androidappbuild.logo.RemoteCarrierLogoFetcher
import com.example.androidappbuild.network.CarrierDirectory
import com.example.androidappbuild.network.CarrierIdentity
import com.example.androidappbuild.network.MobileNetworkTypeObserver
import com.example.androidappbuild.network.NetworkInfoRepository
import com.example.androidappbuild.network.NetworkSnapshot
import com.example.androidappbuild.network.WifiChannelInfo
import com.example.androidappbuild.network.WifiLinkInfo
import com.example.androidappbuild.network.WifiLinkState
import com.example.androidappbuild.network.WifiStatus
import com.example.androidappbuild.ui.WidgetPreviewScreen
import com.example.androidappbuild.ui.WidgetPreviewUiState
import com.example.androidappbuild.ui.forCarrierPreview
import com.example.androidappbuild.ui.theme.AndroidAppbuildTheme
import com.example.androidappbuild.widget.CarrierWidgetProvider
import com.example.androidappbuild.widget.WidgetPreferences
import com.example.androidappbuild.widget.WidgetRefreshScheduler
import java.util.concurrent.Executors

/**
 * Companion activity for testing the transparent widget preview, granting Wi-Fi location
 * permissions, and pinning [CarrierWidgetProvider] onto the home screen.
 */
class MainActivity : ComponentActivity() {
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val remoteFetchExecutor = Executors.newCachedThreadPool()
    private lateinit var repository: NetworkInfoRepository
    private lateinit var logoCache: ProviderLogoCache
    private lateinit var widgetPreferences: WidgetPreferences
    private var connectivityManager: ConnectivityManager? = null
    private var wifiNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private var cellularNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private val mobileNetworkTypeObserver = MobileNetworkTypeObserver()
    private var statusReceiver: BroadcastReceiver? = null

    private var selectedPreset: CarrierIdentity? = null
    private var isRandomSelection: Boolean = false
    private var simulateMlo: Boolean = false
    private var isGrayscaleIcon: Boolean = false
    private var useSimProviderForIcon: Boolean = false
    private var uiState by mutableStateOf<WidgetPreviewUiState?>(null)

    private val fineLocationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refreshState(statusNote = null)
        CarrierWidgetProvider.refreshAllWidgets(this)
    }

    private val backgroundLocationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        refreshState(statusNote = null)
        CarrierWidgetProvider.refreshAllWidgets(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val configureWidgetId = intent?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (configureWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            setResult(
                RESULT_OK,
                Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, configureWidgetId),
            )
        }

        enableEdgeToEdge()
        repository = NetworkInfoRepository(this)
        logoCache = ProviderLogoCache(this)
        widgetPreferences = WidgetPreferences(this)
        val initialSettings = widgetPreferences.getSettings()
        isGrayscaleIcon = initialSettings.isGrayscaleIcon
        useSimProviderForIcon = initialSettings.useSimProviderForIcon
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

        // Seed immediate synchronous state so first Compose frame renders without flicker.
        val initialCarrier = CarrierIdentity(displayName = "")
        val initialLogo = logoCache.getImmediate(initialCarrier, grayscale = isGrayscaleIcon)
        uiState = WidgetPreviewUiState(
            snapshot = NetworkSnapshot(initialCarrier, WifiStatus(connected = false)),
            logoBitmap = initialLogo.bitmap,
            logoCacheKey = initialLogo.cacheKey,
            logoFromCache = initialLogo.fromCache,
            logoSource = initialLogo.source,
            cacheExpiresAtMs = initialLogo.expiresAtMs,
            isFetchingRemoteLogo = initialLogo.needsRemoteRefresh,
            cacheStats = logoCache.getStats(),
            isGrayscaleIcon = isGrayscaleIcon,
            useSimProviderForIcon = useSimProviderForIcon,
            hasFineLocation = hasPermission(Manifest.permission.ACCESS_FINE_LOCATION),
            hasBackgroundLocation = hasBackgroundPermission(),
        )

        setContent {
            AndroidAppbuildTheme {
                val state = uiState ?: return@AndroidAppbuildTheme
                WidgetPreviewScreen(
                    uiState = state,
                    presets = PRESETS,
                    onSelectPreset = { preset ->
                        selectedPreset = preset
                        isRandomSelection = false
                        refreshState(statusNote = null)
                    },
                    onPickRandomPreset = ::pickRandomProvider,
                    onToggleSimulateMlo = { enabled ->
                        simulateMlo = enabled
                        refreshState(statusNote = null)
                    },
                    onToggleGrayscaleIcon = { enabled ->
                        isGrayscaleIcon = enabled
                        widgetPreferences.isGrayscaleIcon = enabled
                        refreshState(
                            statusNote = if (enabled) {
                                "Switched network icon to greyscale"
                            } else {
                                "Switched network icon to full color"
                            },
                        )
                        CarrierWidgetProvider.refreshAllWidgets(this)
                    },
                    onToggleUseSimProviderIcon = { enabled ->
                        useSimProviderForIcon = enabled
                        widgetPreferences.useSimProviderForIcon = enabled
                        refreshState(
                            statusNote = if (enabled) {
                                "Using SIM provider for widget icon"
                            } else {
                                "Using current cell network for widget icon"
                            },
                        )
                        CarrierWidgetProvider.refreshAllWidgets(this)
                    },
                    onRefresh = {
                        refreshState(statusNote = "Refreshed widget and preview")
                        CarrierWidgetProvider.refreshAllWidgets(this)
                    },
                    onClearCache = {
                        logoCache.clearCache()
                        refreshState(statusNote = "Cleared logo cache and regenerated")
                        CarrierWidgetProvider.refreshAllWidgets(this)
                    },
                    onPinWidget = ::requestPinWidget,
                    onRequestFineLocation = {
                        fineLocationLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                            ),
                        )
                    },
                    onRequestBackgroundLocation = {
                        backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        registerLiveNetworkListener()
        mobileNetworkTypeObserver.register(this) { refreshState(statusNote = null) }
        registerStatusReceiver()
        refreshState(statusNote = null)
    }

    override fun onStop() {
        unregisterStatusReceiver()
        unregisterLiveNetworkListener()
        mobileNetworkTypeObserver.unregister()
        super.onStop()
    }

    override fun onDestroy() {
        ioExecutor.shutdownNow()
        remoteFetchExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun pickRandomProvider() {
        val currentName = uiState?.snapshot?.carrier?.displayName
        val candidates = RANDOM_CARRIER_POOL.filterNot {
            it.displayName.equals(currentName, ignoreCase = true)
        }
        val picked = (candidates.ifEmpty { RANDOM_CARRIER_POOL }).random()
        selectedPreset = picked
        isRandomSelection = true
        refreshState(statusNote = "Random provider: ${picked.displayName}")
    }

    private fun refreshState(statusNote: String?) {
        val preset = selectedPreset
        val randomSelection = isRandomSelection
        val mloSimulated = simulateMlo
        val grayscale = isGrayscaleIcon
        val useSimProvider = useSimProviderForIcon
        ioExecutor.execute {
            val liveSnapshot = repository.getNetworkSnapshotBlocking()
            val baseSnapshot = liveSnapshot.forCarrierPreview(preset)
            val displaySnapshot = if (mloSimulated) {
                baseSnapshot.copy(
                    wifi = WifiStatus(
                        connected = true,
                        ssid = liveSnapshot.wifi.ssid ?: "HomeWiFi7",
                        frequencyMhz = 5180,
                        channelInfo = WifiChannelInfo(36, "5 GHz"),
                        mloLinks = listOf(
                            WifiLinkInfo(
                                linkId = 0,
                                channel = 36,
                                band = "5 GHz",
                                frequencyMhz = 5180,
                                state = WifiLinkState.ACTIVE,
                            ),
                            WifiLinkInfo(
                                linkId = 1,
                                channel = 37,
                                band = "6 GHz",
                                frequencyMhz = 6135,
                                state = WifiLinkState.ACTIVE,
                            ),
                            WifiLinkInfo(
                                linkId = 2,
                                channel = 6,
                                band = "2.4 GHz",
                                frequencyMhz = 2437,
                                state = WifiLinkState.IDLE,
                            ),
                        ),
                    ),
                )
            } else {
                baseSnapshot
            }
            val logoCarrier = displaySnapshot.iconCarrier(useSimProvider)
            val immediate = logoCache.getImmediate(logoCarrier, grayscale = grayscale)
            val shouldFetchRemote = immediate.needsRemoteRefresh &&
                logoCarrier.hasCellularService &&
                !logoCarrier.isAirplaneMode
            val fineGranted = hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
            val bgGranted = hasBackgroundPermission()
            val immediateStats = logoCache.getStats()

            runOnUiThread {
                if (
                    isDestroyed ||
                    isFinishing ||
                    selectedPreset != preset ||
                    isRandomSelection != randomSelection ||
                    simulateMlo != mloSimulated ||
                    isGrayscaleIcon != grayscale ||
                    useSimProviderForIcon != useSimProvider
                ) {
                    return@runOnUiThread
                }
                uiState = WidgetPreviewUiState(
                    snapshot = displaySnapshot,
                    logoBitmap = immediate.bitmap,
                    logoCacheKey = immediate.cacheKey,
                    logoFromCache = immediate.fromCache,
                    logoSource = immediate.source,
                    cacheExpiresAtMs = immediate.expiresAtMs,
                    isFetchingRemoteLogo = shouldFetchRemote,
                    cacheStats = immediateStats,
                    selectedPreset = preset,
                    isRandomSelection = randomSelection,
                    simulateMlo = mloSimulated,
                    isGrayscaleIcon = grayscale,
                    useSimProviderForIcon = useSimProvider,
                    hasFineLocation = fineGranted,
                    hasBackgroundLocation = bgGranted,
                    statusMessage = statusNote,
                )
            }

            if (shouldFetchRemote) {
                remoteFetchExecutor.execute {
                    fetchAndUpgradeLogo(logoCarrier, immediate.cacheKey, preset, grayscale, useSimProvider)
                }
            }
        }
    }

    private fun fetchAndUpgradeLogo(
        logoCarrier: CarrierIdentity,
        requestedCacheKey: String,
        preset: CarrierIdentity?,
        grayscale: Boolean,
        useSimProvider: Boolean,
    ) {
        when (val result = RemoteCarrierLogoFetcher().fetchLogo(logoCarrier)) {
            is LogoFetchResult.Success -> {
                val upgraded = logoCache.storeRemoteLogo(
                    carrier = logoCarrier,
                    rawBitmap = result.bitmap,
                    sourceUrl = result.sourceUrl,
                    grayscale = grayscale,
                )
                val updatedStats = logoCache.getStats()
                runOnUiThread {
                    if (
                        !isDestroyed &&
                        !isFinishing &&
                        selectedPreset == preset &&
                        uiState?.logoCacheKey == requestedCacheKey &&
                        isGrayscaleIcon == grayscale &&
                        useSimProviderForIcon == useSimProvider
                    ) {
                        uiState = uiState?.copy(
                            logoBitmap = upgraded.bitmap,
                            logoCacheKey = upgraded.cacheKey,
                            logoFromCache = upgraded.fromCache,
                            logoSource = upgraded.source,
                            cacheExpiresAtMs = upgraded.expiresAtMs,
                            isFetchingRemoteLogo = false,
                            cacheStats = updatedStats,
                        )
                    }
                }
                CarrierWidgetProvider.refreshAllWidgets(this)
            }
            LogoFetchResult.NotFound -> {
                logoCache.markRemoteNotFound(logoCarrier)
                val updated = logoCache.getImmediate(logoCarrier, grayscale = grayscale)
                val updatedStats = logoCache.getStats()
                runOnUiThread {
                    if (
                        !isDestroyed &&
                        !isFinishing &&
                        selectedPreset == preset &&
                        uiState?.logoCacheKey == requestedCacheKey &&
                        isGrayscaleIcon == grayscale &&
                        useSimProviderForIcon == useSimProvider
                    ) {
                        uiState = uiState?.copy(
                            logoBitmap = updated.bitmap,
                            logoCacheKey = updated.cacheKey,
                            logoFromCache = updated.fromCache,
                            logoSource = updated.source,
                            cacheExpiresAtMs = updated.expiresAtMs,
                            isFetchingRemoteLogo = false,
                            cacheStats = updatedStats,
                        )
                    }
                }
            }
            is LogoFetchResult.NetworkError -> {
                runOnUiThread {
                    if (
                        !isDestroyed &&
                        !isFinishing &&
                        selectedPreset == preset &&
                        uiState?.logoCacheKey == requestedCacheKey &&
                        isGrayscaleIcon == grayscale &&
                        useSimProviderForIcon == useSimProvider
                    ) {
                        uiState = uiState?.copy(isFetchingRemoteLogo = false)
                    }
                }
            }
        }
    }

    private fun requestPinWidget() {
        val appWidgetManager = AppWidgetManager.getInstance(this)
        val provider = ComponentName(this, CarrierWidgetProvider::class.java)
        if (appWidgetManager.isRequestPinAppWidgetSupported) {
            appWidgetManager.requestPinAppWidget(provider, null, null)
            uiState = uiState?.copy(statusMessage = "Requested launcher to pin Carrier Widget")
        } else {
            uiState = uiState?.copy(
                statusMessage = "Long-press your home screen -> Widgets -> Carrier Widget",
            )
        }
    }

    private fun registerLiveNetworkListener() {
        val cm = connectivityManager ?: return
        if (wifiNetworkCallback == null) {
            val wifiRequest = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            val wifiCb = object : ConnectivityManager.NetworkCallback(
                ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO,
            ) {
                override fun onAvailable(network: Network) = onLiveNetworkEvent("Wi-Fi onAvailable")
                override fun onLost(network: Network) = onLiveNetworkEvent("Wi-Fi onLost")
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
                    onLiveNetworkEvent("Wi-Fi onCapabilitiesChanged")
            }
            try {
                cm.registerNetworkCallback(wifiRequest, wifiCb)
                wifiNetworkCallback = wifiCb
            } catch (e: RuntimeException) {
                Log.w(TAG, "MainActivity: failed to register Wi-Fi callback", e)
                wifiNetworkCallback = null
            }
        }

        if (cellularNetworkCallback == null) {
            val cellRequest = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .build()
            val cellCb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = onLiveNetworkEvent("Cellular onAvailable")
                override fun onLost(network: Network) = onLiveNetworkEvent("Cellular onLost")
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
                    onLiveNetworkEvent("Cellular onCapabilitiesChanged")
            }
            try {
                cm.registerNetworkCallback(cellRequest, cellCb)
                cellularNetworkCallback = cellCb
            } catch (e: RuntimeException) {
                Log.w(TAG, "MainActivity: failed to register Cellular callback", e)
                cellularNetworkCallback = null
            }
        }
    }

    private fun onLiveNetworkEvent(event: String) {
        Log.d(TAG, "MainActivity: $event")
        refreshState(statusNote = null)
        WidgetRefreshScheduler.scheduleDebouncedRefresh(this)
    }

    private fun unregisterLiveNetworkListener() {
        val cm = connectivityManager ?: return
        wifiNetworkCallback?.let { cb ->
            try {
                cm.unregisterNetworkCallback(cb)
            } catch (e: RuntimeException) {
                Log.w(TAG, "MainActivity: failed to unregister Wi-Fi callback", e)
            } finally {
                wifiNetworkCallback = null
            }
        }
        cellularNetworkCallback?.let { cb ->
            try {
                cm.unregisterNetworkCallback(cb)
            } catch (e: RuntimeException) {
                Log.w(TAG, "MainActivity: failed to unregister Cellular callback", e)
            } finally {
                cellularNetworkCallback = null
            }
        }
    }

    private fun registerStatusReceiver() {
        if (statusReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_AIRPLANE_MODE_CHANGED) {
                    val enabled = intent.getBooleanExtra("state", false)
                    Log.d(TAG, "MainActivity: airplane mode changed (enabled=$enabled)")
                    refreshState(statusNote = null)
                    WidgetRefreshScheduler.scheduleDebouncedRefresh(this@MainActivity)
                } else if (intent.action == CarrierDirectory.ACTION_UPDATED) {
                    refreshState(statusNote = null)
                }
            }
        }
        try {
            registerReceiver(
                receiver,
                IntentFilter(Intent.ACTION_AIRPLANE_MODE_CHANGED).apply {
                    addAction(CarrierDirectory.ACTION_UPDATED)
                },
                Context.RECEIVER_NOT_EXPORTED,
            )
            statusReceiver = receiver
        } catch (e: RuntimeException) {
            Log.w(TAG, "MainActivity: failed to register status receiver", e)
            statusReceiver = null
        }
    }

    private fun unregisterStatusReceiver() {
        val receiver = statusReceiver ?: return
        try {
            unregisterReceiver(receiver)
        } catch (e: RuntimeException) {
            Log.w(TAG, "MainActivity: failed to unregister status receiver", e)
        } finally {
            statusReceiver = null
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun hasBackgroundPermission(): Boolean =
        hasPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    companion object {
        private const val TAG = "AndroidAppbuild"

        private val PRESETS: List<CarrierIdentity?> = listOf(
            null,
            CarrierIdentity("T-Mobile", "310", "260", false, "US"),
            CarrierIdentity("NTT DOCOMO", "440", "10", true, "JP"),
            CarrierIdentity("Swisscom", "228", "01", true, "CH"),
            CarrierIdentity("Vodafone", "234", "15", true, "GB"),
            CarrierIdentity("Orange", "208", "01", true, "FR"),
            CarrierIdentity("Telstra", "505", "01", true, "AU"),
            CarrierIdentity("Acme Wireless", "999", "99", true, "XX"),
            CarrierIdentity("No Service", hasCellularService = false, isAirplaneMode = false),
            CarrierIdentity("Airplane Mode", hasCellularService = false, isAirplaneMode = true),
        )

        private val RANDOM_CARRIER_POOL: List<CarrierIdentity> = listOf(
            CarrierIdentity("Verizon", "311", "480", false, "US"),
            CarrierIdentity("AT&T", "310", "410", false, "US"),
            CarrierIdentity("Google Fi", "310", "260", false, "US"),
            CarrierIdentity("Mint Mobile", "310", "240", false, "US"),
            CarrierIdentity("T-Mobile", "310", "260", false, "US"),
            CarrierIdentity("Deutsche Telekom", "262", "01", true, "DE"),
            CarrierIdentity("NTT DOCOMO", "440", "10", true, "JP"),
            CarrierIdentity("SoftBank", "440", "20", true, "JP"),
            CarrierIdentity("KDDI", "440", "50", true, "JP"),
            CarrierIdentity("Swisscom", "228", "01", true, "CH"),
            CarrierIdentity("Vodafone", "234", "15", true, "GB"),
            CarrierIdentity("O2 UK", "234", "10", true, "GB"),
            CarrierIdentity("EE", "234", "30", true, "GB"),
            CarrierIdentity("Three UK", "234", "20", true, "GB"),
            CarrierIdentity("Orange", "208", "01", true, "FR"),
            CarrierIdentity("SFR", "208", "10", true, "FR"),
            CarrierIdentity("Bouygues Telecom", "208", "20", true, "FR"),
            CarrierIdentity("Telstra", "505", "01", true, "AU"),
            CarrierIdentity("Optus", "505", "02", true, "AU"),
            CarrierIdentity("Singtel", "525", "01", true, "SG"),
            CarrierIdentity("SK Telecom", "450", "05", true, "KR"),
            CarrierIdentity("Rogers", "302", "720", true, "CA"),
            CarrierIdentity("Bell", "302", "610", true, "CA"),
            CarrierIdentity("Telus", "302", "220", true, "CA"),
            CarrierIdentity("Movistar", "214", "07", true, "ES"),
            CarrierIdentity("TIM", "222", "01", true, "IT"),
            CarrierIdentity("KPN", "204", "08", true, "NL"),
            CarrierIdentity("Telenor", "242", "01", true, "NO"),
            CarrierIdentity("Telia", "240", "01", true, "SE"),
            CarrierIdentity("Airtel", "404", "10", true, "IN"),
            CarrierIdentity("Jio", "405", "854", true, "IN"),
            CarrierIdentity("Acme Wireless", "999", "99", true, "XX"),
        )
    }
}
