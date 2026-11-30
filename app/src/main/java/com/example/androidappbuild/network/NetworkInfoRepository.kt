package com.example.androidappbuild.network

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.MloLink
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
            return CarrierIdentity(
                displayName = "Airplane Mode",
                hasCellularService = false,
                isAirplaneMode = true,
            )
        }

        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            ?: return CarrierIdentity(
                displayName = "No Service",
                hasCellularService = false,
                isAirplaneMode = false,
            )

        val pinnedTm = resolvePinnedTelephonyManager(tm)

        val serviceState = readServiceState(pinnedTm ?: tm)
        if (serviceState != null && serviceState.state != ServiceState.STATE_IN_SERVICE) {
            return CarrierIdentity(
                displayName = "No Service",
                hasCellularService = false,
                isAirplaneMode = false,
            )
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

        val displayName = resolveNetworkOperatorName(mccMnc) ?: rawNetworkName
        if (displayName.isNullOrBlank()) {
            return CarrierIdentity(
                displayName = "No Service",
                hasCellularService = false,
                isAirplaneMode = false,
            )
        }

        val isRoaming = try {
            pinnedTm?.isNetworkRoaming ?: tm.isNetworkRoaming
        } catch (_: SecurityException) {
            false
        }

        val countryIso = firstNonEmpty(managers) { manager ->
            listOf(manager.networkCountryIso)
        }?.uppercase()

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

        val resolvedSimName = simName
            ?: resolveNetworkOperatorName(simMccMnc?.let { "${it.first}${it.second}" })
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

    fun getCarrierName(): String = getCarrierIdentity().displayName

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

        if (!isWifiConnected(cm)) {
            return WifiStatus(connected = false)
        }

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

        fun needsMoreInfo(): Boolean =
            ssid == null ||
                frequencyMhz == null ||
                mloLinks.isEmpty()

        val activeInfo = cm.activeNetwork?.let {
            cm.getNetworkCapabilities(it)?.transportInfo as? WifiInfo
        }
        absorbWifiInfo(activeInfo)

        if (needsMoreInfo()) {
            absorbWifiInfo(fetchWifiInfoWithLocationFlag(cm, timeoutMs))
        }

        if (needsMoreInfo()) {
            try {
                @Suppress("DEPRECATION")
                val legacyInfo = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                    ?.connectionInfo
                absorbWifiInfo(legacyInfo)
            } catch (_: SecurityException) {
                // Location permission not granted yet.
            }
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

    @SuppressLint("MissingPermission")
    private fun isWifiConnected(cm: ConnectivityManager): Boolean =
        cm.activeNetwork?.let {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        } == true

    @SuppressLint("MissingPermission")
    private fun fetchWifiInfoWithLocationFlag(
        cm: ConnectivityManager,
        timeoutMs: Long,
    ): WifiInfo? {
        val resultRef = AtomicReference<WifiInfo?>(null)
        val latch = CountDownLatch(1)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val info = capabilities.transportInfo as? WifiInfo
                if (info != null) {
                    resultRef.compareAndSet(null, info)
                    latch.countDown()
                }
            }
        }

        return try {
            cm.registerNetworkCallback(request, callback)
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            resultRef.get()
        } catch (_: SecurityException) {
            null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            resultRef.get()
        } finally {
            try {
                cm.unregisterNetworkCallback(callback)
            } catch (_: IllegalArgumentException) {
                // Already unregistered or registration failed.
            }
        }
    }

    companion object {
        private val PLMN_OPERATOR_NAMES: Map<String, String> = buildMap {
            // T-Mobile US
            listOf(
                "310260", "310240", "310160", "310200", "310210", "310220", "310230",
                "310250", "310270", "310310", "310490", "310660", "310800", "312250",
            ).forEach { put(it, "T-Mobile") }

            // AT&T US
            listOf(
                "310410", "310070", "310090", "310150", "310170",
                "310560", "310680", "311180", "313100",
            ).forEach { put(it, "AT&T") }

            // Verizon US
            put("311480", "Verizon")
            put("310004", "Verizon")
            put("310012", "Verizon")
            (311270..311279).forEach { put(it.toString(), "Verizon") }
            (311280..311289).forEach { put(it.toString(), "Verizon") }
            (311481..311489).forEach { put(it.toString(), "Verizon") }

            // UScellular
            put("311580", "UScellular")
            put("311220", "UScellular")

            // Dish / Boost
            put("313340", "Dish Wireless")

            // International MNOs
            put("23415", "Vodafone")
            put("23410", "O2")
            put("23430", "EE")
            put("23420", "Three")
            put("26201", "Deutsche Telekom")
            put("26202", "Vodafone")
            put("26203", "O2")
            put("26207", "O2")
            put("20801", "Orange")
            put("20810", "SFR")
            put("20820", "Bouygues Telecom")
            put("22801", "Swisscom")
            put("302720", "Rogers")
            put("302610", "Bell")
            put("302220", "Telus")
            put("44010", "NTT DOCOMO")
            put("44020", "SoftBank")
            put("44050", "KDDI")
            put("50501", "Telstra")
            put("50502", "Optus")
            put("52501", "Singtel")
            put("45005", "SK Telecom")
            put("21407", "Movistar")
            put("22201", "TIM")
            put("20408", "KPN")
            put("24201", "Telenor")
            put("24001", "Telia")
        }

        /**
         * Resolves a physical cell network PLMN (MCC+MNC) to its underlying mobile network
         * operator name so MVNO SIM overrides reflect the actual registered cellular network.
         */
        fun resolveNetworkOperatorName(mccMnc: String?): String? {
            val normalized = mccMnc?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return PLMN_OPERATOR_NAMES[normalized]
        }
    }
}
