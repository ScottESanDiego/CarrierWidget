package com.example.androidappbuild.network

import android.net.wifi.ScanResult

/**
 * Wi-Fi channel number and frequency band derived from a center frequency in MHz.
 */
data class WifiChannelInfo(
    val channel: Int,
    val band: String,
)

/**
 * Converts Wi-Fi center frequencies (2.4 / 5 / 6 GHz) to/from IEEE 802.11 channel numbers,
 * maps Android ScanResult bands, and cleans SSIDs.
 */
object WifiChannelMapper {
    fun fromFrequencyMhz(frequencyMhz: Int): WifiChannelInfo? = when {
        frequencyMhz in 2412..2472 && (frequencyMhz - 2407) % 5 == 0 ->
            WifiChannelInfo((frequencyMhz - 2407) / 5, "2.4 GHz")
        frequencyMhz == 2484 ->
            WifiChannelInfo(14, "2.4 GHz")
        frequencyMhz in 5160..5885 && (frequencyMhz - 5000) % 5 == 0 ->
            WifiChannelInfo((frequencyMhz - 5000) / 5, "5 GHz")
        frequencyMhz == 5935 ->
            WifiChannelInfo(2, "6 GHz")
        frequencyMhz in 5955..7115 && (frequencyMhz - 5950) % 5 == 0 ->
            WifiChannelInfo((frequencyMhz - 5950) / 5, "6 GHz")
        else -> null
    }

    /**
     * Converts an IEEE 802.11 channel number and band label into its center frequency in MHz.
     */
    fun toFrequencyMhz(channel: Int, band: String): Int? = when (band) {
        "2.4 GHz" -> when {
            channel in 1..13 -> 2407 + channel * 5
            channel == 14 -> 2484
            else -> null
        }
        "5 GHz" -> if (channel in 32..177) 5000 + channel * 5 else null
        "6 GHz" -> when {
            channel == 2 -> 5935
            channel in 1..233 -> 5950 + channel * 5
            else -> null
        }
        else -> null
    }

    /**
     * Maps an Android [ScanResult] Wi-Fi band constant to a human-readable band label.
     */
    fun bandLabelFromScanResultBand(scanResultBand: Int): String? = when (scanResultBand) {
        ScanResult.WIFI_BAND_24_GHZ -> "2.4 GHz"
        ScanResult.WIFI_BAND_5_GHZ -> "5 GHz"
        ScanResult.WIFI_BAND_6_GHZ -> "6 GHz"
        ScanResult.WIFI_BAND_60_GHZ -> "60 GHz"
        else -> null
    }

    /**
     * Returns a compact band label suitable for tight widget layouts.
     */
    fun shortBandLabel(band: String): String = when (band) {
        "2.4 GHz" -> "2.4G"
        "5 GHz" -> "5G"
        "6 GHz" -> "6G"
        "60 GHz" -> "60G"
        else -> band
    }

    fun cleanSsid(rawSsid: String?): String? {
        if (rawSsid.isNullOrBlank()) return null
        val trimmed = rawSsid.trim().removeSurrounding("\"")
        if (trimmed.isBlank()) return null
        if (trimmed.equals("<unknown ssid>", ignoreCase = true)) return null
        if (trimmed.equals("0x", ignoreCase = true)) return null
        return trimmed
    }
}
