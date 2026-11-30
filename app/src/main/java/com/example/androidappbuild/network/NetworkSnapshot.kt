package com.example.androidappbuild.network

import android.content.Context
import com.example.androidappbuild.R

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
    fun formatLine(context: Context, compact: Boolean = false): String {
        val bandLabel = if (compact) WifiChannelMapper.shortBandLabel(band) else band
        val label = context.getString(R.string.wifi_overlay_channel, bandLabel, channel)
        return if (state == WifiLinkState.IDLE) {
            context.getString(R.string.wifi_overlay_idle_link, label)
        } else {
            label
        }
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

    fun formatOverlayText(context: Context, compact: Boolean = false): String? {
        if (!connected) return null
        val header = ssid ?: context.getString(R.string.wifi_label)
        if (isMlo) {
            val linkLines = displayMloLinks.map { it.formatLine(context, compact = compact) }
            return "$header\n${linkLines.joinToString("\n")}"
        }
        val detailLine = channelInfo?.let {
            WifiLinkInfo(
                channel = it.channel,
                band = it.band,
                frequencyMhz = null,
            ).formatLine(context, compact = compact)
        }
        return when {
            detailLine != null -> "$header\n$detailLine"
            ssid != null -> ssid
            else -> context.getString(R.string.wifi_overlay_no_ssid)
        }
    }
}

/** Packet registration as reported by Android for the selected subscription. */
enum class CellularRegistration {
    UNKNOWN,
    REGISTERED,
    NOT_REGISTERED,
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
    val hasCellularService: Boolean = !isAirplaneMode && displayName.isNotBlank(),
    val mobileNetworkType: String? = null,
    val registration: CellularRegistration = if (hasCellularService) {
        CellularRegistration.REGISTERED
    } else {
        CellularRegistration.NOT_REGISTERED
    },
) {
    val hasCarrierName: Boolean
        get() = !isAirplaneMode && registration != CellularRegistration.NOT_REGISTERED && displayName.isNotBlank()

    val mccMnc: String?
        get() = if (!mcc.isNullOrBlank() && !mnc.isNullOrBlank()) "$mcc$mnc" else null

    val formattedMccMnc: String?
        get() = if (!mcc.isNullOrBlank() && !mnc.isNullOrBlank()) "$mcc-$mnc" else null

    companion object {
        fun noService() = CarrierIdentity(displayName = "", hasCellularService = false)

        fun unknownService() = CarrierIdentity(
            displayName = "",
            registration = CellularRegistration.UNKNOWN,
        )

        fun airplaneMode() = CarrierIdentity(
            displayName = "",
            isAirplaneMode = true,
            hasCellularService = false,
        )

        fun parseOperatorCode(operatorCode: String?): Pair<String, String>? {
            val trimmed = operatorCode?.trim() ?: return null
            if (trimmed.length !in 5..6) return null
            if (!trimmed.all { it in '0'..'9' }) return null
            return trimmed.substring(0, 3) to trimmed.substring(3)
        }
    }
}

fun CarrierIdentity.displayLabel(context: Context): String = when {
    isAirplaneMode -> context.getString(R.string.carrier_airplane_mode)
    hasCarrierName -> displayName
    registration == CellularRegistration.NOT_REGISTERED -> context.getString(R.string.carrier_no_service)
    registration == CellularRegistration.REGISTERED -> context.getString(R.string.carrier_name_unavailable)
    else -> context.getString(R.string.carrier_registration_unknown)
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
        carrier.isAirplaneMode || carrier.registration == CellularRegistration.NOT_REGISTERED -> carrier
        useSimProvider && simCarrier != null && simCarrier.hasCarrierName -> simCarrier
        else -> carrier
    }
}
