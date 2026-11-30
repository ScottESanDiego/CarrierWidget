package com.example.androidappbuild.network

import android.net.Network
import android.net.wifi.WifiInfo

/** In-memory observations from the callbacks shared by the widget and the preview. */
internal object NetworkObservations {
    val mobile = MobileNetworkTypeObserver()
    private val wifiByNetwork = mutableMapOf<Network, WifiInfo>()
    private val availableWifi = mutableSetOf<Network>()
    private val wifiProbeClaims = mutableMapOf<Network, Any>()

    @Synchronized
    fun wifiInfo(network: Network): WifiInfo? = wifiByNetwork[network]

    @Synchronized
    fun onlyWifiNetwork(): Network? = availableWifi.singleOrNull()

    @Synchronized
    fun hasMultipleWifiNetworks(): Boolean = availableWifi.size > 1

    @Synchronized
    fun wifiAvailable(network: Network) {
        availableWifi.add(network)
    }

    @Synchronized
    fun wifiLost(network: Network) {
        availableWifi.remove(network)
        wifiByNetwork.remove(network)
        wifiProbeClaims.remove(network)
    }

    @Synchronized
    fun claimWifiLocationProbe(network: Network): Any? {
        if (network in wifiProbeClaims || wifiByNetwork[network]?.let { !isSsidRedacted(it) } == true) return null
        if (network !in availableWifi) {
            // A direct read can arrive before the shared callback. Keep only one such network.
            wifiByNetwork.keys.retainAll(availableWifi)
            wifiProbeClaims.keys.retainAll(availableWifi)
        }
        return Any().also { wifiProbeClaims[network] = it }
    }

    /** A probe from before a permission change or network loss cannot repopulate the cache. */
    @Synchronized
    fun seedWifi(network: Network, claim: Any, info: WifiInfo) {
        val current = wifiByNetwork[network]
        if (wifiProbeClaims[network] === claim && (current == null || isSsidRedacted(current))) {
            wifiByNetwork[network] = info
        }
    }

    @Synchronized
    fun updateWifi(network: Network, info: WifiInfo?) {
        val current = wifiByNetwork[network]
        if (info != null && (current == null || isSsidRedacted(current) || !isSsidRedacted(info))) {
            wifiByNetwork[network] = info
        }
    }

    @Synchronized
    fun invalidateWifi() {
        wifiByNetwork.clear()
        wifiProbeClaims.clear()
    }

    @Synchronized
    fun invalidateRedactedWifi() {
        wifiByNetwork.entries.removeIf { isSsidRedacted(it.value) }
        wifiProbeClaims.clear()
    }

    private fun isSsidRedacted(info: WifiInfo): Boolean = WifiChannelMapper.cleanSsid(info.ssid) == null

    @Synchronized
    fun clearWifi() {
        availableWifi.clear()
        invalidateWifi()
    }
}
