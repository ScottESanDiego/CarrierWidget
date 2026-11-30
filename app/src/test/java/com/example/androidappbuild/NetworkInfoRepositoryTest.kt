package com.example.androidappbuild

import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.androidappbuild.network.resolveConnectedWifiStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(AndroidJUnit4::class)
@Config(sdk = [37])
class NetworkInfoRepositoryTest {
    @Test
    fun `complete single-link Wi-Fi skips both fallback reads`() {
        val status = resolveConnectedWifiStatus(
            activeInfo = wifiInfo("Home", ScanResult.WIFI_STANDARD_11AX),
            locationInfo = { error("Unnecessary location probe") },
            legacyInfo = { error("Unnecessary legacy read") },
        )

        assertTrue(status.connected)
        assertEquals("Home", status.ssid)
        assertEquals(36, status.channelInfo?.channel)
        assertTrue(status.mloLinks.isEmpty())
    }

    @Test
    fun `Wi-Fi 7 with no reported links probes once without a legacy read`() {
        val info = wifiInfo("Home", ScanResult.WIFI_STANDARD_11BE)
        var probes = 0
        val status = resolveConnectedWifiStatus(
            activeInfo = info,
            locationInfo = {
                probes++
                info
            },
            legacyInfo = { error("No links is a valid result") },
        )

        assertEquals(1, probes)
        assertEquals("Home", status.ssid)
        assertTrue(status.mloLinks.isEmpty())
    }

    @Test
    fun `redacted SSID is retried and a legacy read can still recover it`() {
        val status = resolveConnectedWifiStatus(
            activeInfo = wifiInfo(null, ScanResult.WIFI_STANDARD_11AX),
            locationInfo = { null },
            legacyInfo = { wifiInfo("Home", ScanResult.WIFI_STANDARD_11AX) },
        )

        assertEquals("Home", status.ssid)
        assertEquals(36, status.channelInfo?.channel)
    }

    private fun wifiInfo(ssid: String?, standard: Int): WifiInfo {
        val info = WifiInfo.Builder().apply {
            if (ssid != null) setSsid(ssid.toByteArray())
        }.build()
        shadowOf(info).setFrequency(5180)
        ReflectionHelpers.setField(info, "mWifiStandard", standard)
        return info
    }
}
