package com.example.androidappbuild

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.telephony.TelephonyManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.androidappbuild.network.CellularRegistration
import com.example.androidappbuild.network.NetworkInfoRepository
import com.example.androidappbuild.network.NetworkObservations
import com.example.androidappbuild.network.resolveConnectedWifiStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowSubscriptionManager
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

    @Test
    fun `queued redacted callbacks allow one location probe and preserve its usable result`() {
        val network = ShadowNetwork.newInstance(91)
        val redacted = wifiInfo(null, ScanResult.WIFI_STANDARD_11AX)
        val usable = wifiInfo("Home", ScanResult.WIFI_STANDARD_11AX)

        try {
            NetworkObservations.wifiAvailable(network)
            NetworkObservations.updateWifi(network, redacted)
            val backgroundProbe = checkNotNull(NetworkObservations.claimWifiLocationProbe(network))
            NetworkObservations.invalidateRedactedWifi()

            NetworkObservations.updateWifi(network, redacted)
            NetworkObservations.seedWifi(network, backgroundProbe, usable)
            assertSame(redacted, NetworkObservations.wifiInfo(network))

            val foregroundProbe = checkNotNull(NetworkObservations.claimWifiLocationProbe(network))
            assertNull(NetworkObservations.claimWifiLocationProbe(network))
            NetworkObservations.seedWifi(network, foregroundProbe, usable)
            NetworkObservations.updateWifi(network, redacted)
            assertSame(usable, NetworkObservations.wifiInfo(network))

            NetworkObservations.wifiLost(network)
            NetworkObservations.wifiAvailable(network)
            checkNotNull(NetworkObservations.claimWifiLocationProbe(network))
        } finally {
            NetworkObservations.clearWifi()
        }
    }

    @Test
    fun `snapshot uses the active data SIM even while registration is unknown`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY_RADIO_ACCESS, true)
        val base = checkNotNull(context.getSystemService(TelephonyManager::class.java))
        val active = ReflectionHelpers.callConstructor(
            TelephonyManager::class.java,
            ReflectionHelpers.ClassParameter.from(Context::class.java, context),
        )
        shadowOf(base).setTelephonyManagerForSubscriptionId(11, base)
        shadowOf(base).setTelephonyManagerForSubscriptionId(12, active)
        shadowOf(base).setDataNetworkType(TelephonyManager.NETWORK_TYPE_LTE)
        shadowOf(active).setDataNetworkType(TelephonyManager.NETWORK_TYPE_NR)
        ShadowSubscriptionManager.setDefaultDataSubscriptionId(11)
        ShadowSubscriptionManager.setActiveDataSubscriptionId(12)

        val carrier = NetworkInfoRepository(context).getNetworkSnapshotBlocking(timeoutMs = 0).carrier

        assertEquals("5G", carrier.mobileNetworkType)
        assertEquals(CellularRegistration.UNKNOWN, carrier.registration)
        assertFalse(carrier.hasCellularService)
    }

    @Test
    @Suppress("DEPRECATION") // The shadow sets the active route using NetworkInfo.
    fun `only permitted consumers use observed SSID and ambiguous VPN hides Wi-Fi details`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        shadowOf(checkNotNull(app.getSystemService(LocationManager::class.java))).setLocationEnabled(true)
        val cm = checkNotNull(app.getSystemService(ConnectivityManager::class.java))
        val shadow = shadowOf(cm)
        shadow.setActiveNetworkInfo(checkNotNull(cm.getNetworkInfo(ConnectivityManager.TYPE_WIFI)))
        val activeWifi = checkNotNull(cm.activeNetwork)
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadow.setNetworkCapabilities(activeWifi, capabilities)

        try {
            NetworkObservations.wifiAvailable(activeWifi)
            NetworkObservations.updateWifi(activeWifi, wifiInfo("Home", ScanResult.WIFI_STANDARD_11AX))
            val preview = NetworkInfoRepository(app, foregroundWifiLocation = true)
            assertEquals("Home", preview.getWifiStatusBlocking(timeoutMs = 0).ssid)
            assertNull(NetworkInfoRepository(app).getWifiStatusBlocking(timeoutMs = 0).ssid)

            val vpn = ShadowNetworkCapabilities.newInstance()
            shadowOf(vpn).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            shadowOf(vpn).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            shadow.setNetworkCapabilities(activeWifi, vpn)
            NetworkObservations.wifiAvailable(ShadowNetwork.newInstance(91))
            val ambiguous = preview.getWifiStatusBlocking(timeoutMs = 0)
            assertTrue(ambiguous.connected)
            assertNull(ambiguous.ssid)
            assertNull(ambiguous.channelInfo)
        } finally {
            NetworkObservations.clearWifi()
        }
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
