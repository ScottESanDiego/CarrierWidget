package com.example.androidappbuild.widget

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.MloLink
import android.net.wifi.WifiInfo
import android.util.Log
import com.example.androidappbuild.network.MobileNetworkTypeObserver
import com.example.androidappbuild.network.WifiChannelMapper

/**
 * Registers and unregisters persistent in-process network callbacks, an airplane-mode receiver,
 * and smart single-shot OS [PendingIntent] fallbacks for inactive transports so the widget wakes
 * on connectivity changes without polling.
 */
object WidgetNetworkMonitor {
    const val ACTION_NETWORK_EVENT = "com.example.androidappbuild.ACTION_NETWORK_EVENT"
    private const val TAG = "AndroidAppbuild"
    private const val REQUEST_CODE_WIFI = 4210
    private const val REQUEST_CODE_CELLULAR = 4211

    private val monitoredTransports = listOf(
        NetworkCapabilities.TRANSPORT_WIFI to REQUEST_CODE_WIFI,
        NetworkCapabilities.TRANSPORT_CELLULAR to REQUEST_CODE_CELLULAR,
    )

    private val lock = Any()
    private val mobileNetworkTypeObserver = MobileNetworkTypeObserver()
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null
    private var cellularCallback: ConnectivityManager.NetworkCallback? = null
    private var defaultNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private var airplaneModeReceiver: BroadcastReceiver? = null
    private var airplaneModeContext: Context? = null

    @Volatile
    private var lastSeenWifiSignature: String? = null

    @SuppressLint("MissingPermission")
    fun register(context: Context, armPendingIntents: Boolean = true) {
        val appContext = context.applicationContext ?: context
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return

        synchronized(lock) {
            mobileNetworkTypeObserver.register(appContext) {
                WidgetRefreshScheduler.scheduleDebouncedRefresh(appContext)
            }
            if (wifiCallback == null) {
                val cb = createWifiNetworkCallback(appContext)
                val request = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                try {
                    cm.registerNetworkCallback(request, cb)
                    wifiCallback = cb
                    Log.d(TAG, "WidgetNetworkMonitor: registered in-process Wi-Fi callback")
                } catch (e: RuntimeException) {
                    Log.w(TAG, "WidgetNetworkMonitor: failed to register Wi-Fi callback", e)
                }
            }

            if (cellularCallback == null) {
                val cb = createCellularNetworkCallback(appContext)
                val request = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                try {
                    cm.registerNetworkCallback(request, cb)
                    cellularCallback = cb
                    Log.d(TAG, "WidgetNetworkMonitor: registered in-process Cellular callback")
                } catch (e: RuntimeException) {
                    Log.w(TAG, "WidgetNetworkMonitor: failed to register Cellular callback", e)
                }
            }

            if (defaultNetworkCallback == null) {
                try {
                    val defaultWifi = cm.activeNetwork?.takeIf { network ->
                        cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                    }
                    val cb = createDefaultNetworkCallback(appContext, defaultWifi)
                    cm.registerDefaultNetworkCallback(cb)
                    defaultNetworkCallback = cb
                    Log.d(TAG, "WidgetNetworkMonitor: registered default network callback")
                } catch (e: RuntimeException) {
                    Log.w(TAG, "WidgetNetworkMonitor: failed to register default network callback", e)
                }
            }

            if (airplaneModeReceiver == null) {
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(ctx: Context, intent: Intent) {
                        if (intent.action == Intent.ACTION_AIRPLANE_MODE_CHANGED) {
                            val enabled = intent.getBooleanExtra("state", false)
                            Log.d(TAG, "WidgetNetworkMonitor: airplane mode changed (enabled=$enabled)")
                            WidgetRefreshScheduler.scheduleDebouncedRefresh(appContext)
                        }
                    }
                }
                try {
                    appContext.registerReceiver(
                        receiver,
                        IntentFilter(Intent.ACTION_AIRPLANE_MODE_CHANGED),
                        Context.RECEIVER_NOT_EXPORTED,
                    )
                    airplaneModeReceiver = receiver
                    airplaneModeContext = appContext
                    Log.d(TAG, "WidgetNetworkMonitor: registered airplane mode receiver")
                } catch (e: RuntimeException) {
                    Log.w(TAG, "WidgetNetworkMonitor: failed to register airplane mode receiver", e)
                }
            }

            if (armPendingIntents) {
                armPendingIntentsLocked(appContext, cm)
            }
        }
    }

    fun unregister(context: Context) {
        val appContext = context.applicationContext ?: context
        val cm = appContext.getSystemService(ConnectivityManager::class.java)

        synchronized(lock) {
            lastSeenWifiSignature = null
            mobileNetworkTypeObserver.unregister()

            wifiCallback?.let { cb ->
                try {
                    cm?.unregisterNetworkCallback(cb)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "WidgetNetworkMonitor: failed to unregister Wi-Fi callback", e)
                }
                wifiCallback = null
            }

            cellularCallback?.let { cb ->
                try {
                    cm?.unregisterNetworkCallback(cb)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "WidgetNetworkMonitor: failed to unregister Cellular callback", e)
                }
                cellularCallback = null
            }

            defaultNetworkCallback?.let { cb ->
                try {
                    cm?.unregisterNetworkCallback(cb)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "WidgetNetworkMonitor: failed to unregister default network callback", e)
                }
                defaultNetworkCallback = null
            }

            airplaneModeReceiver?.let { receiver ->
                val targetContext = airplaneModeContext ?: appContext
                try {
                    targetContext.unregisterReceiver(receiver)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "WidgetNetworkMonitor: failed to unregister airplane mode receiver", e)
                }
                airplaneModeReceiver = null
                airplaneModeContext = null
            }

            for ((_, requestCode) in monitoredTransports) {
                cancelPendingIntent(appContext, cm, requestCode)
            }
            Log.d(TAG, "WidgetNetworkMonitor: unregistered all network callbacks and receivers")
        }
    }

    internal fun wifiCapabilitiesSignature(wifiInfo: WifiInfo?): String? {
        if (wifiInfo == null) return null
        val ssid = WifiChannelMapper.cleanSsid(wifiInfo.ssid)
        val frequencyMhz = wifiInfo.frequency.takeIf { it > 0 }
        val mloLinks = wifiInfo.associatedMloLinks
            .ifEmpty { wifiInfo.affiliatedMloLinks }
            .asSequence()
            .filter {
                it.state == MloLink.MLO_LINK_STATE_ACTIVE ||
                    it.state == MloLink.MLO_LINK_STATE_IDLE
            }
            .sortedWith(compareBy<MloLink>({ it.band }, { it.channel }, { it.state }))
            .map { "${it.band}:${it.channel}:${it.state}" }
            .distinct()
            .joinToString(",")
        if (ssid == null && frequencyMhz == null && mloLinks.isEmpty()) {
            return null
        }
        return "${ssid.orEmpty()}|${frequencyMhz ?: ""}|$mloLinks"
    }

    @SuppressLint("MissingPermission")
    private fun armPendingIntentsLocked(
        appContext: Context,
        cm: ConnectivityManager,
    ) {
        val activeCapabilities = try {
            cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        } catch (e: RuntimeException) {
            Log.w(TAG, "WidgetNetworkMonitor: failed to query active network capabilities", e)
            null
        }

        for ((transportType, requestCode) in monitoredTransports) {
            val isActive = activeCapabilities != null &&
                activeCapabilities.hasTransport(transportType) &&
                activeCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            if (isActive) {
                cancelPendingIntent(appContext, cm, requestCode)
            } else {
                armPendingIntentLocked(appContext, cm, transportType, requestCode)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun armPendingIntentLocked(
        appContext: Context,
        cm: ConnectivityManager,
        transportType: Int,
        requestCode: Int,
    ) {
        val request = NetworkRequest.Builder()
            .addTransportType(transportType)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val pendingIntent = buildPendingIntent(
            appContext = appContext,
            requestCode = requestCode,
            flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        ) ?: return
        try {
            cm.registerNetworkCallback(request, pendingIntent)
            Log.d(
                TAG,
                "WidgetNetworkMonitor: armed PendingIntent fallback for transport=$transportType",
            )
        } catch (e: RuntimeException) {
            Log.w(
                TAG,
                "WidgetNetworkMonitor: failed to register PendingIntent for transport=$transportType",
                e,
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun rearmPendingIntentIfInactive(
        appContext: Context,
        transportType: Int,
        requestCode: Int,
    ) {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        synchronized(lock) {
            val isRegistered = when (transportType) {
                NetworkCapabilities.TRANSPORT_WIFI -> wifiCallback != null
                NetworkCapabilities.TRANSPORT_CELLULAR -> cellularCallback != null
                else -> false
            }
            if (!isRegistered) return

            val isActive = try {
                cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }?.let { caps ->
                    caps.hasTransport(transportType) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "WidgetNetworkMonitor: failed to query active network capabilities", e)
                null
            } == true

            if (isActive) {
                cancelPendingIntent(appContext, cm, requestCode)
            } else {
                armPendingIntentLocked(appContext, cm, transportType, requestCode)
            }
        }
    }

    private fun createWifiNetworkCallback(
        appContext: Context,
    ): ConnectivityManager.NetworkCallback =
        object : ConnectivityManager.NetworkCallback(
            ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO,
        ) {
            override fun onAvailable(network: Network) {
                lastSeenWifiSignature = null
                Log.d(TAG, "WidgetNetworkMonitor: Wi-Fi onAvailable")
                WidgetRefreshScheduler.scheduleDebouncedRefresh(appContext)
            }

            override fun onLost(network: Network) {
                lastSeenWifiSignature = null
                Log.d(TAG, "WidgetNetworkMonitor: Wi-Fi onLost")
                rearmPendingIntentIfInactive(
                    appContext = appContext,
                    transportType = NetworkCapabilities.TRANSPORT_WIFI,
                    requestCode = REQUEST_CODE_WIFI,
                )
                WidgetRefreshScheduler.scheduleDebouncedRefresh(appContext)
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                val sig = wifiCapabilitiesSignature(networkCapabilities.transportInfo as? WifiInfo)
                if (sig != null && sig == lastSeenWifiSignature) return
                lastSeenWifiSignature = sig
                Log.d(TAG, "WidgetNetworkMonitor: Wi-Fi capabilities changed")
                WidgetRefreshScheduler.scheduleDebouncedRefresh(appContext)
            }
        }

    private fun createCellularNetworkCallback(
        appContext: Context,
    ): ConnectivityManager.NetworkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                Log.d(TAG, "WidgetNetworkMonitor: Cellular onAvailable")
                WidgetRefreshScheduler.scheduleDebouncedRefresh(appContext)
            }

            override fun onLost(network: Network) {
                Log.d(TAG, "WidgetNetworkMonitor: Cellular onLost")
                rearmPendingIntentIfInactive(
                    appContext = appContext,
                    transportType = NetworkCapabilities.TRANSPORT_CELLULAR,
                    requestCode = REQUEST_CODE_CELLULAR,
                )
                WidgetRefreshScheduler.scheduleDebouncedRefresh(appContext)
            }
        }

    private fun createDefaultNetworkCallback(
        appContext: Context,
        initialDefaultWifi: Network?,
    ): ConnectivityManager.NetworkCallback =
        object : ConnectivityManager.NetworkCallback() {
            private var defaultWifiNetwork = initialDefaultWifi

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val wifiNetwork = network.takeIf { capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
                updateDefaultWifiNetwork(wifiNetwork)
            }

            override fun onLost(network: Network) {
                updateDefaultWifiNetwork(null)
            }

            private fun updateDefaultWifiNetwork(network: Network?) {
                if (defaultWifiNetwork == network) return
                defaultWifiNetwork = network
                Log.d(TAG, "WidgetNetworkMonitor: default Wi-Fi network changed")
                WidgetRefreshScheduler.scheduleDebouncedRefresh(appContext)
            }
        }

    private fun cancelPendingIntent(
        appContext: Context,
        cm: ConnectivityManager?,
        requestCode: Int,
    ) {
        val pendingIntent = buildPendingIntent(
            appContext = appContext,
            requestCode = requestCode,
            flags = PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        ) ?: return
        try {
            cm?.unregisterNetworkCallback(pendingIntent)
        } catch (e: RuntimeException) {
            Log.w(TAG, "WidgetNetworkMonitor: failed to unregister PendingIntent ($requestCode)", e)
        }
        pendingIntent.cancel()
    }

    private fun buildPendingIntent(
        appContext: Context,
        requestCode: Int,
        flags: Int,
    ): PendingIntent? {
        val intent = Intent(appContext, CarrierWidgetProvider::class.java).apply {
            action = ACTION_NETWORK_EVENT
        }
        return PendingIntent.getBroadcast(appContext, requestCode, intent, flags)
    }
}
