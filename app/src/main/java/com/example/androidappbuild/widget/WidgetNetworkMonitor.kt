package com.example.androidappbuild.widget

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.MloLink
import android.net.wifi.WifiInfo
import android.util.Log
import com.example.androidappbuild.network.NetworkObservations
import com.example.androidappbuild.network.WifiChannelMapper
import com.example.androidappbuild.network.selectedDataSubscriptionId
import java.util.UUID

/**
 * Registers and unregisters persistent in-process network callbacks
 * and smart single-shot OS [PendingIntent] fallbacks for inactive transports so the widget wakes
 * on connectivity changes without polling.
 */
object WidgetNetworkMonitor {
    const val ACTION_NETWORK_EVENT = "com.example.androidappbuild.ACTION_NETWORK_EVENT"
    private const val TAG = "AndroidAppbuild"
    private const val REQUEST_CODE_WIFI = 4210
    private const val REQUEST_CODE_CELLULAR = 4211

    private const val FALLBACK_PREFS = "widget_network_fallbacks"

    private val monitoredTransports = mapOf(
        NetworkCapabilities.TRANSPORT_WIFI to REQUEST_CODE_WIFI,
        NetworkCapabilities.TRANSPORT_CELLULAR to REQUEST_CODE_CELLULAR,
    )

    private val lock = Any()
    private var observingWidgets = false
    private val previewListeners = mutableSetOf<() -> Unit>()
    private val transportCallbacks = mutableMapOf<Int, TransportCallback>()
    private val armedFallbacks = mutableMapOf<Int, PendingIntent>()
    private var defaultNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private var observedDataSubscriptionId: Int? = null
    private var migratedLegacyFallbacks = false

    fun register(context: Context, armPendingIntents: Boolean = true) {
        val appContext = context.applicationContext ?: context
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return

        synchronized(lock) {
            val widgetStart = !observingWidgets
            observingWidgets = true
            val startedTransports = ensureCallbacksLocked(appContext, cm)
            if (armPendingIntents || widgetStart || startedTransports) {
                retireLegacyFallbacks(appContext, cm)
                for (callback in transportCallbacks.values) callback.updateFallbackLocked()
            }
        }
    }

    fun unregister(context: Context) {
        val appContext = context.applicationContext ?: context
        val cm = appContext.getSystemService(ConnectivityManager::class.java)

        synchronized(lock) {
            observingWidgets = false
            for (requestCode in monitoredTransports.values) cancelFallbackLocked(appContext, cm, requestCode)
            retireLegacyFallbacks(appContext, cm)
            releaseUnusedCallbacksLocked(cm)
        }
    }

    internal fun addPreviewListener(context: Context, listener: () -> Unit) {
        val appContext = context.applicationContext ?: context
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        synchronized(lock) {
            // Foreground permission can expose SSID details redacted when only widgets were active.
            if (previewListeners.isEmpty()) NetworkObservations.invalidateRedactedWifi()
            previewListeners.add(listener)
            ensureCallbacksLocked(appContext, cm)
        }
    }

    internal fun removePreviewListener(context: Context, listener: () -> Unit) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        synchronized(lock) {
            previewListeners.remove(listener)
            releaseUnusedCallbacksLocked(cm)
        }
    }

    internal fun invalidateWifiObservation() {
        synchronized(lock) {
            NetworkObservations.invalidateWifi()
        }
    }

    /** Relays the platform telephony broadcasts even when only the preview is open. */
    internal fun onTelephonyChanged(context: Context) {
        val appContext = context.applicationContext ?: context
        val listeners = synchronized(lock) {
            if (!observingWidgets && previewListeners.isEmpty()) return
            bindMobileObserver(appContext)
            previewListeners.toList()
        }
        listeners.forEach { it() }
    }

    /**
     * Checks the active data ID while the preview is visible. The Android callback for automatic
     * active-data switches requires a phone-state permission that the app does not request.
     */
    internal fun checkPreviewSubscription(context: Context) {
        val appContext = context.applicationContext ?: context
        val listeners = synchronized(lock) {
            if (previewListeners.isEmpty()) return
            val current = selectedDataSubscriptionId()
            if (observedDataSubscriptionId == current) return
            bindMobileObserver(appContext, current)
            if (observingWidgets) WidgetRefreshScheduler.scheduleDebouncedRefresh(appContext)
            previewListeners.toList()
        }
        listeners.forEach { it() }
    }

    @SuppressLint("MissingPermission")
    private fun ensureCallbacksLocked(appContext: Context, cm: ConnectivityManager): Boolean {
        bindMobileObserver(appContext)
        val newCallbacks = mutableListOf<TransportCallback>()
        for ((transport, requestCode) in monitoredTransports) {
            if (transport in transportCallbacks) continue
            val callback = TransportCallback(appContext, cm, transport, requestCode)
            try {
                cm.registerNetworkCallback(callback.request, callback)
                transportCallbacks[transport] = callback
                newCallbacks.add(callback)
                Log.d(TAG, "WidgetNetworkMonitor: registered callback for transport=$transport")
            } catch (e: RuntimeException) {
                Log.w(TAG, "WidgetNetworkMonitor: failed to register callback for transport=$transport", e)
            }
        }

        if (defaultNetworkCallback == null) {
            try {
                val defaultRoute = cm.activeNetwork?.let { network ->
                    cm.getNetworkCapabilities(network)?.let {
                        DefaultRoute(network, it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
                    }
                }
                val callback = createDefaultNetworkCallback(appContext, defaultRoute)
                cm.registerDefaultNetworkCallback(callback)
                defaultNetworkCallback = callback
                Log.d(TAG, "WidgetNetworkMonitor: registered default network callback")
            } catch (e: RuntimeException) {
                Log.w(TAG, "WidgetNetworkMonitor: failed to register default network callback", e)
            }
        }

        // Seed only newly registered callbacks before the first asynchronous availability delivery.
        if (newCallbacks.isNotEmpty()) {
            val available = readAvailableNetworks(cm)
            for (callback in newCallbacks) {
                for ((network, capabilities) in available) {
                    if (callback.request.canBeSatisfiedBy(capabilities)) callback.trackAvailable(network)
                }
            }
        }
        return newCallbacks.isNotEmpty()
    }

    private fun releaseUnusedCallbacksLocked(cm: ConnectivityManager?) {
        if (observingWidgets || previewListeners.isNotEmpty()) return
        NetworkObservations.mobile.unregister()
        observedDataSubscriptionId = null
        NetworkObservations.clearWifi()
        val callbacks = transportCallbacks.values.toList() + listOfNotNull(defaultNetworkCallback)
        transportCallbacks.clear()
        defaultNetworkCallback = null
        for (callback in callbacks) {
            try {
                cm?.unregisterNetworkCallback(callback)
            } catch (e: RuntimeException) {
                Log.w(TAG, "WidgetNetworkMonitor: failed to unregister network callback", e)
            }
        }
    }

    private fun bindMobileObserver(appContext: Context, id: Int? = selectedDataSubscriptionId()) {
        observedDataSubscriptionId = id
        NetworkObservations.mobile.register(appContext, id) { notifyNetworkChange(appContext) }
    }

    private fun notifyNetworkChange(appContext: Context) {
        val listeners = synchronized(lock) {
            if (!observingWidgets && previewListeners.isEmpty()) return
            // A handoff can change the active SIM even when the configured default stays put.
            bindMobileObserver(appContext)
            if (observingWidgets) WidgetRefreshScheduler.scheduleDebouncedRefresh(appContext)
            previewListeners.toList()
        }
        listeners.forEach { it() }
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

    @Suppress("DEPRECATION") // One initial snapshot before asynchronous callback delivery.
    @SuppressLint("MissingPermission")
    private fun readAvailableNetworks(cm: ConnectivityManager): Map<Network, NetworkCapabilities> =
        try {
            cm.allNetworks.mapNotNull { network ->
                cm.getNetworkCapabilities(network)?.let { network to it }
            }.toMap()
        } catch (e: RuntimeException) {
            Log.w(TAG, "WidgetNetworkMonitor: initial network capabilities unavailable", e)
            emptyMap()
        }

    private class TransportCallback(
        private val appContext: Context,
        private val cm: ConnectivityManager,
        private val transport: Int,
        private val requestCode: Int,
    ) : ConnectivityManager.NetworkCallback(
        if (transport == NetworkCapabilities.TRANSPORT_WIFI) {
            ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO
        } else {
            0
        },
    ) {
        val request = NetworkRequest.Builder()
            .addTransportType(transport)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val activeNetworks = mutableSetOf<Network>()
        private val wifiSignatures = mutableMapOf<Network, String?>()

        override fun onAvailable(network: Network) {
            synchronized(lock) {
                if (transportCallbacks[transport] !== this) return
                trackAvailable(network)
                updateFallbackLocked()
            }
            Log.d(TAG, "WidgetNetworkMonitor: onAvailable transport=$transport")
            notifyNetworkChange(appContext)
        }

        override fun onLost(network: Network) {
            synchronized(lock) {
                if (transportCallbacks[transport] !== this) return
                activeNetworks.remove(network)
                wifiSignatures.remove(network)
                if (transport == NetworkCapabilities.TRANSPORT_WIFI) NetworkObservations.wifiLost(network)
                updateFallbackLocked()
            }
            Log.d(TAG, "WidgetNetworkMonitor: onLost transport=$transport")
            notifyNetworkChange(appContext)
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (transport != NetworkCapabilities.TRANSPORT_WIFI) return
            val wifiInfo = networkCapabilities.transportInfo as? WifiInfo
            val signature = wifiCapabilitiesSignature(wifiInfo)
            synchronized(lock) {
                if (transportCallbacks[transport] !== this) return
                NetworkObservations.updateWifi(network, wifiInfo)
                if (wifiSignatures.containsKey(network) && signature == wifiSignatures[network]) return
                wifiSignatures[network] = signature
            }
            Log.d(TAG, "WidgetNetworkMonitor: Wi-Fi capabilities changed")
            notifyNetworkChange(appContext)
        }

        fun updateFallbackLocked() {
            if (!observingWidgets) return
            if (activeNetworks.isEmpty()) {
                armFallbackLocked(appContext, cm, request, requestCode)
            } else {
                cancelFallbackLocked(appContext, cm, requestCode)
            }
        }

        fun trackAvailable(network: Network) {
            activeNetworks.add(network)
            if (transport == NetworkCapabilities.TRANSPORT_WIFI) NetworkObservations.wifiAvailable(network)
        }
    }

    private data class DefaultRoute(val network: Network, val usesWifi: Boolean)

    private fun createDefaultNetworkCallback(
        appContext: Context,
        initialRoute: DefaultRoute?,
    ): ConnectivityManager.NetworkCallback =
        object : ConnectivityManager.NetworkCallback() {
            private var route = initialRoute

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val current = DefaultRoute(network, capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
                synchronized(lock) {
                    if (defaultNetworkCallback !== this || route == current) return
                    route = current
                }
                notifyNetworkChange(appContext)
            }

            override fun onLost(network: Network) {
                synchronized(lock) {
                    if (defaultNetworkCallback !== this || route?.network != network) return
                    route = null
                }
                notifyNetworkChange(appContext)
            }
        }

    @SuppressLint("MissingPermission")
    private fun armFallbackLocked(
        context: Context,
        cm: ConnectivityManager,
        request: NetworkRequest,
        requestCode: Int,
    ) {
        if (requestCode in armedFallbacks) return
        cancelFallbackLocked(context, cm, requestCode)
        // ConnectivityService matches Intent filters and releases a delivered fallback later.
        // A fresh identifier keeps transport requests and rapid re-arms independent.
        val identifier = UUID.randomUUID().toString()
        val pendingIntent = buildFallback(context, requestCode, identifier, PendingIntent.FLAG_UPDATE_CURRENT)
            ?: return
        val preferences = context.getSharedPreferences(FALLBACK_PREFS, Context.MODE_PRIVATE)
        preferences.edit().putString(requestCode.toString(), identifier).apply()
        try {
            cm.registerNetworkCallback(request, pendingIntent)
            armedFallbacks[requestCode] = pendingIntent
            Log.d(TAG, "WidgetNetworkMonitor: armed PendingIntent fallback request=$requestCode")
        } catch (e: RuntimeException) {
            pendingIntent.cancel()
            preferences.edit().remove(requestCode.toString()).apply()
            Log.w(TAG, "WidgetNetworkMonitor: failed to register PendingIntent request=$requestCode", e)
        }
    }

    private fun cancelFallbackLocked(context: Context, cm: ConnectivityManager?, requestCode: Int) {
        val preferences = context.getSharedPreferences(FALLBACK_PREFS, Context.MODE_PRIVATE)
        val key = requestCode.toString()
        val identifier = preferences.getString(key, null)
        val pendingIntent = armedFallbacks.remove(requestCode) ?: identifier?.let {
            buildFallback(context, requestCode, it, PendingIntent.FLAG_NO_CREATE)
        }
        pendingIntent?.let { cancelFallback(cm, it, requestCode) }
        if (identifier != null) preferences.edit().remove(key).apply()
    }

    private fun retireLegacyFallbacks(context: Context, cm: ConnectivityManager?) {
        if (migratedLegacyFallbacks) return
        for (requestCode in monitoredTransports.values) {
            val legacyIntent = Intent(context, CarrierWidgetProvider::class.java).setAction(ACTION_NETWORK_EVENT)
            PendingIntent.getBroadcast(
                context, requestCode, legacyIntent, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            )?.let { cancelFallback(cm, it, requestCode) }
        }
        migratedLegacyFallbacks = true
    }

    private fun cancelFallback(cm: ConnectivityManager?, pendingIntent: PendingIntent, requestCode: Int) {
        try {
            cm?.unregisterNetworkCallback(pendingIntent)
        } catch (e: RuntimeException) {
            Log.w(TAG, "WidgetNetworkMonitor: failed to unregister PendingIntent request=$requestCode", e)
        }
        pendingIntent.cancel()
    }

    private fun buildFallback(
        context: Context,
        requestCode: Int,
        identifier: String,
        flags: Int,
    ): PendingIntent? {
        val intent = Intent(context, WidgetRefreshReceiver::class.java)
            .setAction(ACTION_NETWORK_EVENT)
            .setIdentifier(identifier)
        return PendingIntent.getBroadcast(context, requestCode, intent, flags or PendingIntent.FLAG_IMMUTABLE)
    }
}
