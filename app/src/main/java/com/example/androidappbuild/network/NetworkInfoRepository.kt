package com.example.androidappbuild.network

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.MloLink
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.provider.Settings
import android.telephony.TelephonyManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Reads active mobile provider name and connected Wi-Fi SSID/channel safely for widget updates.
 */
class NetworkInfoRepository(
    private val context: Context,
    private val foregroundWifiLocation: Boolean = false,
) {
    private data class MobileSubscription(val id: Int, val manager: TelephonyManager)

    fun getNetworkSnapshotBlocking(timeoutMs: Long = 1000L): NetworkSnapshot {
        val airplaneMode = isAirplaneModeEnabled()
        val hasRadio = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_RADIO_ACCESS)
        val subscription = if (airplaneMode || !hasRadio) null else resolveMobileSubscription()
        val carrier = readCarrierIdentity(airplaneMode, hasRadio, subscription)
        return NetworkSnapshot(
            carrier = carrier,
            wifi = getWifiStatusBlocking(timeoutMs),
            simCarrier = subscription?.takeIf {
                carrier.registration != CellularRegistration.NOT_REGISTERED
            }?.let(::readSimCarrier),
        )
    }

    fun getCarrierIdentity(): CarrierIdentity {
        val airplaneMode = isAirplaneModeEnabled()
        val hasRadio = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_RADIO_ACCESS)
        val subscription = if (airplaneMode || !hasRadio) null else resolveMobileSubscription()
        return readCarrierIdentity(airplaneMode, hasRadio, subscription)
    }

    private fun readCarrierIdentity(
        airplaneMode: Boolean,
        hasRadio: Boolean,
        subscription: MobileSubscription?,
    ): CarrierIdentity {
        if (airplaneMode) return CarrierIdentity.airplaneMode()
        if (!hasRadio) return CarrierIdentity.noService()
        if (subscription == null) return CarrierIdentity.unknownService()

        val packet = NetworkObservations.mobile.registrationFor(subscription.id)
        if (packet.state == CellularRegistration.NOT_REGISTERED) return CarrierIdentity.noService()

        val manager = subscription.manager
        val operatorCode = CarrierIdentity.parseOperatorCode(packet.registeredPlmn)
            ?: CarrierIdentity.parseOperatorCode(readTelephony { manager.networkOperator })
        val rawNetworkName = readTelephony { manager.networkOperatorName }?.trim()?.takeIf(String::isNotEmpty)
        val mccMnc = operatorCode?.let { "${it.first}${it.second}" }
        val countryIso = if (mccMnc != null || rawNetworkName != null) {
            readTelephony { manager.networkCountryIso }?.trim()?.takeIf(String::isNotEmpty)?.uppercase()
        } else {
            null
        }
        val displayName = CarrierDirectory.nameFor(context, mccMnc, countryIso) ?: rawNetworkName
        val networkType = try {
            mobileNetworkTypeLabel(manager.dataNetworkType)
        } catch (_: SecurityException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } ?: packet.networkType?.let(::mobileNetworkTypeLabel)

        return CarrierIdentity(
            displayName = displayName.orEmpty(),
            mcc = operatorCode?.first,
            mnc = operatorCode?.second,
            isRoaming = readTelephony { manager.isNetworkRoaming } ?: false,
            countryIso = countryIso,
            hasCellularService = packet.state == CellularRegistration.REGISTERED,
            mobileNetworkType = networkType,
            registration = packet.state,
        )
    }

    fun getSimCarrierIdentity(): CarrierIdentity? =
        if (isAirplaneModeEnabled()) null else resolveMobileSubscription()?.let(::readSimCarrier)

    private fun readSimCarrier(subscription: MobileSubscription): CarrierIdentity? {
        val manager = subscription.manager
        val simName = readTelephony { manager.simOperatorName }?.trim()?.takeIf(String::isNotEmpty)
        val operatorCode = CarrierIdentity.parseOperatorCode(readTelephony { manager.simOperator })
        if (simName == null && operatorCode == null) return null

        val simCountryIso = readTelephony { manager.simCountryIso }
            ?.trim()?.takeIf(String::isNotEmpty)?.uppercase()
        val resolvedSimName = simName ?: CarrierDirectory.nameFor(
            context,
            operatorCode?.let { "${it.first}${it.second}" },
            simCountryIso,
        ) ?: return null

        return CarrierIdentity(
            displayName = resolvedSimName,
            mcc = operatorCode?.first,
            mnc = operatorCode?.second,
            countryIso = simCountryIso,
        )
    }

    fun getCarrierName(): String = getCarrierIdentity().displayLabel(context)

    private fun resolveMobileSubscription(): MobileSubscription? {
        val id = selectedDataSubscriptionId() ?: return null
        val manager = context.getSystemService(TelephonyManager::class.java) ?: return null
        val selectedManager = readTelephony { manager.createForSubscriptionId(id) } ?: return null
        return MobileSubscription(id, selectedManager)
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
    fun getWifiStatusBlocking(timeoutMs: Long = 1000L): WifiStatus {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return WifiStatus(connected = false)
        val network = cm.activeNetwork ?: return WifiStatus(connected = false)
        val capabilities = cm.getNetworkCapabilities(network)
        if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) {
            return WifiStatus(connected = false)
        }

        // The VPN Network is not delivered by a physical Wi-Fi callback. If more than one
        // Wi-Fi is available, the public APIs do not identify the VPN's underlying Wi-Fi.
        val usingVpn = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        val wifiNetwork = if (usingVpn) NetworkObservations.onlyWifiNetwork() else network
        if (wifiNetwork == null) return WifiStatus(connected = true)

        val canReadLocation = canReadWifiLocation()
        val observedInfo = if (canReadLocation) NetworkObservations.wifiInfo(wifiNetwork) else null
        val wifi = resolveConnectedWifiStatus(
            activeInfo = observedInfo ?: capabilities.transportInfo as? WifiInfo,
            locationInfo = {
                if (!canReadLocation || timeoutMs <= 0) return@resolveConnectedWifiStatus null
                val claim = NetworkObservations.claimWifiLocationProbe(wifiNetwork)
                    ?: return@resolveConnectedWifiStatus NetworkObservations.wifiInfo(wifiNetwork)
                fetchWifiInfoWithLocationFlag(cm, wifiNetwork, timeoutMs)?.also {
                    if (cm.activeNetwork == network) NetworkObservations.seedWifi(wifiNetwork, claim, it)
                }
            },
            legacyInfo = {
                if (!canReadLocation || NetworkObservations.hasMultipleWifiNetworks()) {
                    return@resolveConnectedWifiStatus null
                }
                try {
                    @Suppress("DEPRECATION")
                    (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                        ?.connectionInfo
                } catch (_: SecurityException) {
                    null
                }
            },
        )
        val currentNetwork = cm.activeNetwork
        if (currentNetwork != network) {
            val stillOnWifi = currentNetwork?.let(cm::getNetworkCapabilities)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            return WifiStatus(connected = stillOnWifi)
        }
        if (usingVpn && NetworkObservations.onlyWifiNetwork() != wifiNetwork) return WifiStatus(connected = true)
        return if (canReadLocation) wifi else wifi.copy(ssid = null)
    }

    private fun canReadWifiLocation(): Boolean {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        if (!foregroundWifiLocation &&
            context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return context.getSystemService(LocationManager::class.java)?.isLocationEnabled == true
    }

    @SuppressLint("MissingPermission")
    private fun fetchWifiInfoWithLocationFlag(
        cm: ConnectivityManager,
        target: Network,
        timeoutMs: Long,
    ): WifiInfo? {
        val resultRef = AtomicReference<WifiInfo?>(null)
        val latch = CountDownLatch(1)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (network != target) return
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
