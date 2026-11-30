package com.example.androidappbuild.network

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.MloLink
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.provider.Settings
import android.telephony.ServiceState
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Reads active mobile provider name and connected Wi-Fi SSID/channel safely for widget updates.
 */
class NetworkInfoRepository(private val context: Context) {

    fun getNetworkSnapshotBlocking(timeoutMs: Long = 1000L): NetworkSnapshot {
        val carrier = getCarrierIdentity()
        val simCarrier = if (carrier.hasCellularService && !carrier.isAirplaneMode) {
            getSimCarrierIdentity()
        } else {
            null
        }
        return NetworkSnapshot(
            carrier = carrier,
            wifi = getWifiStatusBlocking(timeoutMs),
            simCarrier = simCarrier,
        )
    }

    fun getCarrierIdentity(): CarrierIdentity {
        if (isAirplaneModeEnabled()) {
            return CarrierIdentity.airplaneMode()
        }

        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            ?: return CarrierIdentity.noService()

        val pinnedTm = resolvePinnedTelephonyManager(tm)

        val serviceState = readServiceState(pinnedTm ?: tm)
        if (serviceState != null && serviceState.state != ServiceState.STATE_IN_SERVICE) {
            return CarrierIdentity.noService()
        }

        val managers = listOfNotNull(pinnedTm, tm)

        val parsedMccMnc = managers
            .asSequence()
            .flatMap { manager ->
                safeTelephonyList { listOf(manager.networkOperator) }
            }
            .mapNotNull { CarrierIdentity.parseOperatorCode(it) }
            .firstOrNull()

        val mccMnc = parsedMccMnc?.let { "${it.first}${it.second}" }

        val rawNetworkName = firstNonEmpty(managers) { manager ->
            listOf(manager.networkOperatorName)
        }

        val countryIso = firstNonEmpty(managers) { manager ->
            listOf(manager.networkCountryIso)
        }?.uppercase()

        val displayName = CarrierDirectory.nameFor(context, mccMnc, countryIso) ?: rawNetworkName
        if (displayName.isNullOrBlank()) {
            return CarrierIdentity.noService()
        }

        val isRoaming = try {
            pinnedTm?.isNetworkRoaming ?: tm.isNetworkRoaming
        } catch (_: SecurityException) {
            false
        }

        return CarrierIdentity(
            displayName = displayName,
            mcc = parsedMccMnc?.first,
            mnc = parsedMccMnc?.second,
            isRoaming = isRoaming,
            countryIso = countryIso,
            hasCellularService = true,
            isAirplaneMode = false,
            mobileNetworkType = readMobileNetworkType(pinnedTm ?: tm),
        )
    }

    fun getSimCarrierIdentity(): CarrierIdentity? {
        if (isAirplaneModeEnabled()) {
            return null
        }

        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            ?: return null

        val pinnedTm = resolvePinnedTelephonyManager(tm)
        val managers = listOfNotNull(pinnedTm, tm)

        val simName = firstNonEmpty(managers) { manager ->
            listOf(manager.simOperatorName)
        }

        val simMccMnc = managers
            .asSequence()
            .flatMap { manager ->
                safeTelephonyList { listOf(manager.simOperator) }
            }
            .mapNotNull { CarrierIdentity.parseOperatorCode(it) }
            .firstOrNull()

        val simCountryIso = firstNonEmpty(managers) { manager ->
            listOf(manager.simCountryIso)
        }?.uppercase()

        val resolvedSimName = simName ?: CarrierDirectory.nameFor(
            context,
            simMccMnc?.let { "${it.first}${it.second}" },
            simCountryIso,
        )
        if (resolvedSimName.isNullOrBlank()) {
            return null
        }

        return CarrierIdentity(
            displayName = resolvedSimName,
            mcc = simMccMnc?.first,
            mnc = simMccMnc?.second,
            isRoaming = false,
            countryIso = simCountryIso,
            hasCellularService = true,
            isAirplaneMode = false,
        )
    }

    fun getCarrierName(): String = getCarrierIdentity().displayLabel(context)

    private fun readMobileNetworkType(manager: TelephonyManager): String? =
        try {
            mobileNetworkTypeLabel(manager.dataNetworkType)
        } catch (_: SecurityException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        }

    private fun resolvePinnedTelephonyManager(tm: TelephonyManager): TelephonyManager? =
        try {
            val dataSubId = SubscriptionManager.getDefaultDataSubscriptionId()
            if (dataSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                tm.createForSubscriptionId(dataSubId)
            } else {
                null
            }
        } catch (_: SecurityException) {
            // Fall back to base TelephonyManager if subscription lookup is restricted.
            null
        } catch (_: UnsupportedOperationException) {
            // Device without telephony hardware.
            null
        }

    private fun isAirplaneModeEnabled(): Boolean =
        try {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.AIRPLANE_MODE_ON,
                0,
            ) != 0
        } catch (_: Exception) {
            false
        }

    @SuppressLint("MissingPermission")
    private fun readServiceState(manager: TelephonyManager): ServiceState? =
        try {
            manager.serviceState
        } catch (_: SecurityException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        }

    private fun safeTelephonyList(block: () -> List<String?>): Sequence<String?> =
        try {
            block().asSequence()
        } catch (_: SecurityException) {
            emptySequence()
        }

    private fun firstNonEmpty(
        managers: List<TelephonyManager>,
        selector: (TelephonyManager) -> List<String?>,
    ): String? = managers
        .asSequence()
        .flatMap { manager -> safeTelephonyList { selector(manager) } }
        .mapNotNull { it?.trim() }
        .firstOrNull { it.isNotEmpty() }

    @SuppressLint("MissingPermission")
    fun getWifiStatusBlocking(timeoutMs: Long = 1000L): WifiStatus {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return WifiStatus(connected = false)
        val network = cm.activeNetwork ?: return WifiStatus(connected = false)
        val capabilities = cm.getNetworkCapabilities(network)
        if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) {
            return WifiStatus(connected = false)
        }

        // A VPN can report the Wi-Fi transport of its underlying connection. Its Network
        // will not be delivered by the physical Wi-Fi callback.
        val wifiNetwork = network.takeUnless {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
        return resolveConnectedWifiStatus(
            activeInfo = capabilities.transportInfo as? WifiInfo,
            locationInfo = { fetchWifiInfoWithLocationFlag(cm, wifiNetwork, timeoutMs) },
            legacyInfo = {
                try {
                    @Suppress("DEPRECATION")
                    (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                        ?.connectionInfo
                } catch (_: SecurityException) {
                    null
                }
            },
        )
    }

    @SuppressLint("MissingPermission")
    private fun fetchWifiInfoWithLocationFlag(
        cm: ConnectivityManager,
        target: Network?,
        timeoutMs: Long,
    ): WifiInfo? {
        val resultRef = AtomicReference<WifiInfo?>(null)
        val latch = CountDownLatch(1)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (target != null && network != target) return
                val info = capabilities.transportInfo as? WifiInfo
                if (info != null) {
                    resultRef.compareAndSet(null, info)
                    latch.countDown()
                }
            }

            override fun onLost(network: Network) {
                if (network == target) latch.countDown()
            }
        }

        return try {
            cm.registerNetworkCallback(request, callback)
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            resultRef.get()
        } catch (_: RuntimeException) {
            null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            resultRef.get()
        } finally {
            try {
                cm.unregisterNetworkCallback(callback)
            } catch (_: RuntimeException) {
                // Already unregistered or registration failed.
            }
        }
    }
}

/** Resolves connection details with one optional location-aware probe for redaction or MLO. */
internal fun resolveConnectedWifiStatus(
    activeInfo: WifiInfo?,
    locationInfo: () -> WifiInfo?,
    legacyInfo: () -> WifiInfo?,
): WifiStatus {
    var ssid: String? = null
    var frequencyMhz: Int? = null
    var mloLinks: List<WifiLinkInfo> = emptyList()

    fun absorbWifiInfo(info: WifiInfo?) {
        if (info == null) return
        if (ssid == null) ssid = WifiChannelMapper.cleanSsid(info.ssid)
        if (frequencyMhz == null) frequencyMhz = info.frequency.takeIf { it > 0 }
        if (mloLinks.isEmpty()) {
            mloLinks = extractMloLinks(info)
        }
    }

    fun missingConnectionDetails(): Boolean = ssid == null || frequencyMhz == null
    absorbWifiInfo(activeInfo)

    val knownSingleLinkStandard = activeInfo?.wifiStandard?.let { standard ->
        standard in ScanResult.WIFI_STANDARD_LEGACY until ScanResult.WIFI_STANDARD_11BE
    } == true
    if (missingConnectionDetails() || (mloLinks.isEmpty() && !knownSingleLinkStandard)) {
        absorbWifiInfo(locationInfo())
    }

    if (missingConnectionDetails()) {
        absorbWifiInfo(legacyInfo())
    }

    var channelInfo = frequencyMhz?.let(WifiChannelMapper::fromFrequencyMhz)
    if (frequencyMhz == null && mloLinks.isNotEmpty()) {
        val primaryLink = mloLinks.first()
        frequencyMhz = primaryLink.frequencyMhz
        channelInfo = WifiChannelInfo(primaryLink.channel, primaryLink.band)
    }

    return WifiStatus(
        connected = true,
        ssid = ssid,
        frequencyMhz = frequencyMhz,
        channelInfo = channelInfo,
        mloLinks = mloLinks,
    )
}

/**
 * Extracts active and idle Wi-Fi 7 MLO links from [wifiInfo], deduplicated and sorted with
 * active links first followed by ascending frequency.
 */
private fun extractMloLinks(wifiInfo: WifiInfo): List<WifiLinkInfo> {
    val rawLinks = wifiInfo.associatedMloLinks.ifEmpty { wifiInfo.affiliatedMloLinks }
    if (rawLinks.isEmpty()) return emptyList()

    val deduplicated = linkedMapOf<Pair<String, Int>, WifiLinkInfo>()
    for (link in rawLinks) {
        val state = when (link.state) {
            MloLink.MLO_LINK_STATE_ACTIVE -> WifiLinkState.ACTIVE
            MloLink.MLO_LINK_STATE_IDLE -> WifiLinkState.IDLE
            MloLink.MLO_LINK_STATE_UNASSOCIATED -> WifiLinkState.UNASSOCIATED
            else -> WifiLinkState.UNKNOWN
        }
        if (state != WifiLinkState.ACTIVE && state != WifiLinkState.IDLE) continue

        val band = WifiChannelMapper.bandLabelFromScanResultBand(link.band) ?: continue
        val channel = link.channel.takeIf { it > 0 } ?: continue
        val linkInfo = WifiLinkInfo(
            linkId = link.linkId.takeIf { it >= 0 },
            channel = channel,
            band = band,
            frequencyMhz = WifiChannelMapper.toFrequencyMhz(channel, band),
            state = state,
        )

        val key = band to channel
        val existing = deduplicated[key]
        if (existing == null || (existing.state != WifiLinkState.ACTIVE && state == WifiLinkState.ACTIVE)) {
            deduplicated[key] = linkInfo
        }
    }

    return deduplicated.values.sortedWith(
        compareBy<WifiLinkInfo> { it.state != WifiLinkState.ACTIVE }
            .thenBy { it.frequencyMhz ?: Int.MAX_VALUE }
            .thenBy { it.channel },
    )
}
