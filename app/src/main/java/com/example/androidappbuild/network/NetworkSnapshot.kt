package com.example.androidappbuild.network

/**
 * Association/activity state of a Wi-Fi 7 Multi-Link Operation (MLO) link.
 */
enum class WifiLinkState {
    ACTIVE,
    IDLE,
    UNASSOCIATED,
    UNKNOWN,
}

/**
 * Single Wi-Fi 7 MLO link with channel, band, optional center frequency, and link state.
 */
data class WifiLinkInfo(
    val linkId: Int? = null,
    val channel: Int,
    val band: String,
    val frequencyMhz: Int? = WifiChannelMapper.toFrequencyMhz(channel, band),
    val state: WifiLinkState = WifiLinkState.ACTIVE,
) {
    fun formatLine(compact: Boolean = false): String {
        val bandLabel = if (compact) WifiChannelMapper.shortBandLabel(band) else band
        val stateSuffix = if (state == WifiLinkState.IDLE) " (idle)" else ""
        return "$bandLabel: Ch $channel$stateSuffix"
    }
}

/**
 * Current Wi-Fi connection details formatted for overlay display.
 */
data class WifiStatus(
    val connected: Boolean,
    val ssid: String? = null,
    val frequencyMhz: Int? = null,
    val channelInfo: WifiChannelInfo? = null,
    val mloLinks: List<WifiLinkInfo> = emptyList(),
) {
    val displayMloLinks: List<WifiLinkInfo>
        get() {
            val associated = mloLinks.filter {
                it.state == WifiLinkState.ACTIVE || it.state == WifiLinkState.IDLE
            }
            val source = associated.ifEmpty { mloLinks }
            return source.sortedWith(
                compareBy<WifiLinkInfo> { it.state != WifiLinkState.ACTIVE }
                    .thenBy { it.frequencyMhz ?: Int.MAX_VALUE }
                    .thenBy { it.channel },
            )
        }

    val isMlo: Boolean
        get() = displayMloLinks.size > 1

    fun formatOverlayText(compact: Boolean = false): String? {
        if (!connected) return null
        if (isMlo) {
            val header = ssid ?: "Wi-Fi"
            val linkLines = displayMloLinks.map { it.formatLine(compact = compact) }
            return "$header\n${linkLines.joinToString("\n")}"
        }
        val detailLine = channelInfo?.let {
            WifiLinkInfo(
                channel = it.channel,
                band = it.band,
                frequencyMhz = null,
            ).formatLine(compact = compact)
        }
        return when {
            ssid != null && detailLine != null -> "$ssid\n$detailLine"
            ssid != null -> ssid
            detailLine != null -> "Wi-Fi\n$detailLine"
            else -> "Wi-Fi (grant location for SSID)"
        }
    }
}

/**
 * Mobile carrier identity including operator MCC/MNC, roaming state, and ISO country code.
 */
data class CarrierIdentity(
    val displayName: String,
    val mcc: String? = null,
    val mnc: String? = null,
    val isRoaming: Boolean = false,
    val countryIso: String? = null,
    val isAirplaneMode: Boolean = false,
    val hasCellularService: Boolean = !isAirplaneMode &&
        displayName.isNotBlank() &&
        !displayName.equals("No Service", ignoreCase = true) &&
        !displayName.equals("Airplane Mode", ignoreCase = true),
    val mobileNetworkType: String? = null,
) {
    val mccMnc: String?
        get() = if (!mcc.isNullOrBlank() && !mnc.isNullOrBlank()) "$mcc$mnc" else null

    val formattedMccMnc: String?
        get() = if (!mcc.isNullOrBlank() && !mnc.isNullOrBlank()) "$mcc-$mnc" else null

    companion object {
        fun parseOperatorCode(operatorCode: String?): Pair<String, String>? {
            val trimmed = operatorCode?.trim() ?: return null
            if (trimmed.length !in 5..6) return null
            if (!trimmed.all { it in '0'..'9' }) return null
            return trimmed.substring(0, 3) to trimmed.substring(3)
        }
    }
}

/**
 * Combined mobile provider and Wi-Fi snapshot rendered by the widget and companion preview.
 */
data class NetworkSnapshot(
    val carrier: CarrierIdentity,
    val wifi: WifiStatus,
    val simCarrier: CarrierIdentity? = null,
) {
    constructor(carrierName: String, wifi: WifiStatus) : this(
        carrier = CarrierIdentity(displayName = carrierName),
        wifi = wifi,
    )

    val carrierName: String get() = carrier.displayName

    fun iconCarrier(useSimProvider: Boolean): CarrierIdentity = when {
        carrier.isAirplaneMode || !carrier.hasCellularService -> carrier
        useSimProvider && simCarrier != null && simCarrier.hasCellularService -> simCarrier
        else -> carrier
    }
}
