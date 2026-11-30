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
import android.net.wifi.WifiInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.example.androidappbuild.logo.LogoUpgradeCoordinator
import com.example.androidappbuild.logo.ProviderLogoCache
import com.example.androidappbuild.network.CarrierDirectory
import com.example.androidappbuild.network.CarrierIdentity
import com.example.androidappbuild.network.MobileNetworkTypeObserver
import com.example.androidappbuild.network.NetworkInfoRepository
import com.example.androidappbuild.network.NetworkSnapshot
import com.example.androidappbuild.network.WifiChannelInfo
import com.example.androidappbuild.network.WifiLinkInfo
import com.example.androidappbuild.network.WifiLinkState
import com.example.androidappbuild.network.WifiStatus
import com.example.androidappbuild.network.displayLabel
import com.example.androidappbuild.ui.WidgetPreviewScreen
import com.example.androidappbuild.ui.WidgetPreviewUiState
import com.example.androidappbuild.ui.forCarrierPreview
import com.example.androidappbuild.ui.theme.AndroidAppbuildTheme
import com.example.androidappbuild.widget.CarrierWidgetProvider
import com.example.androidappbuild.widget.WidgetNetworkMonitor
import com.example.androidappbuild.widget.WidgetPreferences
import com.example.androidappbuild.widget.WidgetRefreshScheduler
import java.util.concurrent.Executors

/**
 * Companion activity for testing the transparent widget preview, granting Wi-Fi location
 * permissions, and pinning [CarrierWidgetProvider] onto the home screen.
 */
class MainActivity : ComponentActivity() {
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val previewHandler = Handler(Looper.getMainLooper())
    private val refreshAfterNetworkChange = Runnable { refreshState(statusNote = null) }
    private lateinit var repository: NetworkInfoRepository
    private lateinit var logoCache: ProviderLogoCache
    private lateinit var widgetPreferences: WidgetPreferences
    private var connectivityManager: ConnectivityManager? = null
    private var wifiNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private var cellularNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private val mobileNetworkTypeObserver = MobileNetworkTypeObserver()
    private var statusReceiver: BroadcastReceiver? = null
    private var previewStarted = false
    private var snapshotPending = false
    @Volatile private var refreshGeneration = 0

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
        val isSavedRandom = savedInstanceState?.getBoolean(STATE_RANDOM_SELECTION) == true
        val savedPresetKey = savedInstanceState?.getString(STATE_PRESET_KEY)
        val savedPresetPool = if (isSavedRandom) RANDOM_CARRIER_POOL else PRESETS.filterNotNull()
        selectedPreset = savedPresetPool.firstOrNull { previewKey(it) == savedPresetKey }
        isRandomSelection = isSavedRandom && selectedPreset != null
        simulateMlo = savedInstanceState?.getBoolean(STATE_SIMULATE_MLO) == true

        // Seed immediate synchronous state so first Compose frame renders without flicker.
        val initialSnapshot = NetworkSnapshot(CarrierIdentity.noService(), WifiStatus(connected = false))
            .forCarrierPreview(selectedPreset)
        val initialLogo = logoCache.getImmediate(initialSnapshot.carrier, grayscale = isGrayscaleIcon)
        uiState = WidgetPreviewUiState(
            snapshot = initialSnapshot,
            logoBitmap = initialLogo.bitmap,
            logoCacheKey = initialLogo.cacheKey,
            logoFromCache = initialLogo.fromCache,
            logoSource = initialLogo.source,
            cacheExpiresAtMs = initialLogo.expiresAtMs,
            cacheStats = logoCache.getStats(),
            selectedPreset = selectedPreset,
            isRandomSelection = isRandomSelection,
            simulateMlo = simulateMlo,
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
                            statusNote = getString(
                                if (enabled) R.string.widget_switched_grayscale else R.string.widget_switched_full_color,
                            ),
                        )
                        CarrierWidgetProvider.refreshAllWidgets(this)
                    },
                    onToggleUseSimProviderIcon = { enabled ->
                        useSimProviderForIcon = enabled
                        widgetPreferences.useSimProviderForIcon = enabled
                        refreshState(
                            statusNote = getString(
                                if (enabled) R.string.widget_using_sim_icon else R.string.widget_using_network_icon,
                            ),
                        )
                        CarrierWidgetProvider.refreshAllWidgets(this)
                    },
                    onRefresh = {
                        refreshState(statusNote = getString(R.string.widget_refreshed))
                        CarrierWidgetProvider.refreshAllWidgets(this)
                    },
                    onClearCache = {
                        logoCache.clearCache()
                        refreshState(statusNote = getString(R.string.widget_cache_cleared))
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
        previewStarted = true
        registerStatusReceiver()
        registerLiveNetworkListener()
        mobileNetworkTypeObserver.register(this) { requestLiveRefresh() }
        refreshState(statusNote = null)
    }

    override fun onStop() {
        previewStarted = false
        snapshotPending = false
        refreshGeneration++
        previewHandler.removeCallbacksAndMessages(null)
        unregisterStatusReceiver()
        unregisterLiveNetworkListener()
        mobileNetworkTypeObserver.unregister()
        super.onStop()
    }

    override fun onDestroy() {
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        selectedPreset?.let { outState.putString(STATE_PRESET_KEY, previewKey(it)) }
        outState.putBoolean(STATE_RANDOM_SELECTION, isRandomSelection)
        outState.putBoolean(STATE_SIMULATE_MLO, simulateMlo)
    }

    private fun pickRandomProvider() {
        val currentName = uiState?.snapshot?.carrier?.displayName
        val candidates = RANDOM_CARRIER_POOL.filterNot {
            it.displayName.equals(currentName, ignoreCase = true)
        }
        val picked = (candidates.ifEmpty { RANDOM_CARRIER_POOL }).random()
        selectedPreset = picked
        isRandomSelection = true
        refreshState(statusNote = getString(R.string.preview_random_provider, picked.displayLabel(this)))
    }

    private fun refreshState(statusNote: String?) {
        if (!previewStarted || isFinishing) return
        val generation = ++refreshGeneration
        snapshotPending = true
        val preset = selectedPreset
        val randomSelection = isRandomSelection
        val mloSimulated = simulateMlo
        val grayscale = isGrayscaleIcon
        val useSimProvider = useSimProviderForIcon
        ioExecutor.execute {
            if (refreshGeneration != generation) return@execute
            val liveSnapshot = repository.getNetworkSnapshotBlocking()
            if (refreshGeneration != generation) return@execute
            val baseSnapshot = liveSnapshot.forCarrierPreview(preset)
            val displaySnapshot = if (mloSimulated) {
                baseSnapshot.copy(
                    wifi = WifiStatus(
                        connected = true,
                        ssid = liveSnapshot.wifi.ssid ?: getString(R.string.preview_simulated_ssid),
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
            val fineGranted = hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
            val bgGranted = hasBackgroundPermission()
            val immediateStats = logoCache.getStats()
            if (refreshGeneration != generation) return@execute
            val isFetchingRemoteLogo = LogoUpgradeCoordinator.request(this, logoCarrier, immediate)

            runOnUiThread {
                if (refreshGeneration != generation || !previewStarted || isFinishing) {
                    return@runOnUiThread
                }
                snapshotPending = false
                uiState = WidgetPreviewUiState(
                    snapshot = displaySnapshot,
                    logoBitmap = immediate.bitmap,
                    logoCacheKey = immediate.cacheKey,
                    logoFromCache = immediate.fromCache,
                    logoSource = immediate.source,
                    cacheExpiresAtMs = immediate.expiresAtMs,
                    isFetchingRemoteLogo = isFetchingRemoteLogo,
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
        }
    }

    private fun requestPinWidget() {
        val appWidgetManager = AppWidgetManager.getInstance(this)
        val provider = ComponentName(this, CarrierWidgetProvider::class.java)
        if (appWidgetManager.isRequestPinAppWidgetSupported) {
            appWidgetManager.requestPinAppWidget(provider, null, null)
            uiState = uiState?.copy(statusMessage = getString(R.string.widget_pin_requested))
        } else {
            uiState = uiState?.copy(
                statusMessage = getString(R.string.widget_pin_instructions),
            )
        }
    }

    private fun registerLiveNetworkListener() {
        val cm = connectivityManager ?: return
        if (wifiNetworkCallback == null) {
            val wifiRequest = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val wifiCb = object : ConnectivityManager.NetworkCallback(
                ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO,
            ) {
                private val signatures = mutableMapOf<Network, String?>()

                override fun onAvailable(network: Network) = requestLiveRefresh()

                override fun onLost(network: Network) {
                    signatures.remove(network)
                    requestLiveRefresh()
                }

                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    val signature = WidgetNetworkMonitor.wifiCapabilitiesSignature(capabilities.transportInfo as? WifiInfo)
                    if (signatures.containsKey(network) && signatures[network] == signature) return
                    signatures[network] = signature
                    requestLiveRefresh()
                }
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
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val cellCb = object : ConnectivityManager.NetworkCallback() {
                private val validation = mutableMapOf<Network, Boolean>()

                override fun onAvailable(network: Network) = requestLiveRefresh()

                override fun onLost(network: Network) {
                    validation.remove(network)
                    requestLiveRefresh()
                }

                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    if (validation.put(network, validated) != validated) requestLiveRefresh()
                }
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

    private fun requestLiveRefresh() {
        previewHandler.post {
            if (!previewStarted) return@post
            previewHandler.removeCallbacks(refreshAfterNetworkChange)
            previewHandler.postDelayed(refreshAfterNetworkChange, PREVIEW_REFRESH_DEBOUNCE_MS)
        }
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
                when (intent.action) {
                    Intent.ACTION_AIRPLANE_MODE_CHANGED -> {
                        val enabled = intent.getBooleanExtra("state", false)
                        Log.d(TAG, "MainActivity: airplane mode changed (enabled=$enabled)")
                        previewHandler.removeCallbacks(refreshAfterNetworkChange)
                        refreshState(statusNote = null)
                        WidgetRefreshScheduler.scheduleDebouncedRefresh(this@MainActivity)
                    }
                    CarrierDirectory.ACTION_UPDATED -> requestLiveRefresh()
                    LogoUpgradeCoordinator.ACTION_COMPLETED -> {
                        val cacheKey = intent.getStringExtra(LogoUpgradeCoordinator.EXTRA_CACHE_KEY) ?: return
                        if (snapshotPending || cacheKey == uiState?.logoCacheKey) requestLiveRefresh()
                    }
                }
            }
        }
        try {
            registerReceiver(
                receiver,
                IntentFilter(Intent.ACTION_AIRPLANE_MODE_CHANGED).apply {
                    addAction(CarrierDirectory.ACTION_UPDATED)
                    addAction(LogoUpgradeCoordinator.ACTION_COMPLETED)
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

    private fun previewKey(carrier: CarrierIdentity): String = when {
        carrier.isAirplaneMode -> "airplane"
        !carrier.hasCellularService -> "no_service"
        else -> "${carrier.mccMnc}:${carrier.displayName}"
    }

    companion object {
        private const val TAG = "AndroidAppbuild"
        private const val PREVIEW_REFRESH_DEBOUNCE_MS = 200L
        private const val STATE_PRESET_KEY = "preview_preset_key"
        private const val STATE_RANDOM_SELECTION = "preview_random_selection"
        private const val STATE_SIMULATE_MLO = "preview_simulate_mlo"

        private val PRESETS: List<CarrierIdentity?> = listOf(
            null,
            CarrierIdentity(displayName = "T-Mobile", mcc = "310", mnc = "260", countryIso = "US"),
            CarrierIdentity(displayName = "NTT DOCOMO", mcc = "440", mnc = "10", countryIso = "JP"),
            CarrierIdentity(displayName = "Swisscom", mcc = "228", mnc = "01", countryIso = "CH"),
            CarrierIdentity(displayName = "Vodafone", mcc = "234", mnc = "15", countryIso = "GB"),
            CarrierIdentity(displayName = "Orange", mcc = "208", mnc = "01", countryIso = "FR"),
            CarrierIdentity(displayName = "Telstra", mcc = "505", mnc = "01", countryIso = "AU"),
            CarrierIdentity(displayName = "Acme Wireless", mcc = "999", mnc = "99", countryIso = "XX"),
            CarrierIdentity.noService(),
            CarrierIdentity.airplaneMode(),
        )

        private val RANDOM_CARRIER_POOL: List<CarrierIdentity> = listOf(
            CarrierIdentity(displayName = "Verizon", mcc = "311", mnc = "480", countryIso = "US"),
            CarrierIdentity(displayName = "AT&T", mcc = "310", mnc = "410", countryIso = "US"),
            CarrierIdentity(displayName = "Google Fi", mcc = "310", mnc = "260", countryIso = "US"),
            CarrierIdentity(displayName = "Mint Mobile", mcc = "310", mnc = "240", countryIso = "US"),
            CarrierIdentity(displayName = "T-Mobile", mcc = "310", mnc = "260", countryIso = "US"),
            CarrierIdentity(displayName = "Deutsche Telekom", mcc = "262", mnc = "01", countryIso = "DE"),
            CarrierIdentity(displayName = "NTT DOCOMO", mcc = "440", mnc = "10", countryIso = "JP"),
            CarrierIdentity(displayName = "SoftBank", mcc = "440", mnc = "20", countryIso = "JP"),
            CarrierIdentity(displayName = "KDDI", mcc = "440", mnc = "50", countryIso = "JP"),
            CarrierIdentity(displayName = "Swisscom", mcc = "228", mnc = "01", countryIso = "CH"),
            CarrierIdentity(displayName = "Vodafone", mcc = "234", mnc = "15", countryIso = "GB"),
            CarrierIdentity(displayName = "O2 UK", mcc = "234", mnc = "10", countryIso = "GB"),
            CarrierIdentity(displayName = "EE", mcc = "234", mnc = "30", countryIso = "GB"),
            CarrierIdentity(displayName = "Three UK", mcc = "234", mnc = "20", countryIso = "GB"),
            CarrierIdentity(displayName = "Orange", mcc = "208", mnc = "01", countryIso = "FR"),
            CarrierIdentity(displayName = "SFR", mcc = "208", mnc = "10", countryIso = "FR"),
            CarrierIdentity(displayName = "Bouygues Telecom", mcc = "208", mnc = "20", countryIso = "FR"),
            CarrierIdentity(displayName = "Telstra", mcc = "505", mnc = "01", countryIso = "AU"),
            CarrierIdentity(displayName = "Optus", mcc = "505", mnc = "02", countryIso = "AU"),
            CarrierIdentity(displayName = "Singtel", mcc = "525", mnc = "01", countryIso = "SG"),
            CarrierIdentity(displayName = "SK Telecom", mcc = "450", mnc = "05", countryIso = "KR"),
            CarrierIdentity(displayName = "Rogers", mcc = "302", mnc = "720", countryIso = "CA"),
            CarrierIdentity(displayName = "Bell", mcc = "302", mnc = "610", countryIso = "CA"),
            CarrierIdentity(displayName = "Telus", mcc = "302", mnc = "220", countryIso = "CA"),
            CarrierIdentity(displayName = "Movistar", mcc = "214", mnc = "07", countryIso = "ES"),
            CarrierIdentity(displayName = "TIM", mcc = "222", mnc = "01", countryIso = "IT"),
            CarrierIdentity(displayName = "KPN", mcc = "204", mnc = "08", countryIso = "NL"),
            CarrierIdentity(displayName = "Telenor", mcc = "242", mnc = "01", countryIso = "NO"),
            CarrierIdentity(displayName = "Telia", mcc = "240", mnc = "01", countryIso = "SE"),
            CarrierIdentity(displayName = "Airtel", mcc = "404", mnc = "10", countryIso = "IN"),
            CarrierIdentity(displayName = "Jio", mcc = "405", mnc = "854", countryIso = "IN"),
            CarrierIdentity(displayName = "Acme Wireless", mcc = "999", mnc = "99", countryIso = "XX"),
        )
    }
}
