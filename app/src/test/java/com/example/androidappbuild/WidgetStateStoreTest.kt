package com.example.androidappbuild

import android.content.Context
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.androidappbuild.network.CarrierIdentity
import com.example.androidappbuild.network.NetworkSnapshot
import com.example.androidappbuild.network.WifiChannelInfo
import com.example.androidappbuild.network.WifiLinkInfo
import com.example.androidappbuild.network.WifiLinkState
import com.example.androidappbuild.network.WifiStatus
import com.example.androidappbuild.network.mobileNetworkTypeLabel
import com.example.androidappbuild.widget.WidgetStateStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [37])
class WidgetStateStoreTest {

    private lateinit var store: WidgetStateStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        store = WidgetStateStore(context)
        store.clear()
    }

    @Test
    fun `initial state reports meaningful change and saving suppresses duplicate`() {
        val snapshot = baseSnapshot()

        assertTrue(store.hasMeaningfulChange(snapshot))
        store.saveSnapshot(snapshot)
        assertFalse(store.hasMeaningfulChange(snapshot))
    }

    @Test
    fun `mobile data technology changes refresh the same carrier`() {
        val snapshot = baseSnapshot()
        val lte = mobileNetworkTypeLabel(TelephonyManager.NETWORK_TYPE_LTE)
        val fiveG = mobileNetworkTypeLabel(TelephonyManager.NETWORK_TYPE_NR)
        assertEquals("LTE", lte)
        assertEquals("5G", fiveG)
        assertEquals("IWLAN", mobileNetworkTypeLabel(TelephonyManager.NETWORK_TYPE_IWLAN))
        assertNull(mobileNetworkTypeLabel(TelephonyManager.NETWORK_TYPE_UNKNOWN))
        store.saveSnapshot(snapshot.copy(carrier = snapshot.carrier.copy(mobileNetworkType = lte)))

        assertTrue(store.hasMeaningfulChange(snapshot.copy(carrier = snapshot.carrier.copy(mobileNetworkType = fiveG))))
    }

    @Test
    fun `an older rendering fingerprint triggers one redraw even on the same network`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val snapshot = baseSnapshot()
        val oldFingerprint = WidgetStateStore.fingerprint(snapshot).substringAfter('|')
        context.getSharedPreferences(WidgetStateStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(WidgetStateStore.KEY_LAST_FINGERPRINT, oldFingerprint).apply()

        assertTrue(store.hasMeaningfulChange(snapshot))
        store.saveSnapshot(snapshot)
        assertFalse(store.hasMeaningfulChange(snapshot))
    }

    @Test
    fun `carrier displayName, mccMnc, and roaming changes report meaningful change`() {
        val baseline = baseSnapshot()
        store.saveSnapshot(baseline)

        assertFalse(
            store.hasMeaningfulChange(
                baseline.copy(carrier = baseline.carrier.copy(displayName = "  T-Mobile  ")),
            ),
        )
        assertFalse(
            store.hasMeaningfulChange(
                baseline.copy(carrier = baseline.carrier.copy(countryIso = "CA")),
            ),
        )
        assertTrue(
            store.hasMeaningfulChange(
                baseline.copy(carrier = baseline.carrier.copy(displayName = "Verizon")),
            ),
        )
        assertTrue(
            store.hasMeaningfulChange(
                baseline.copy(carrier = baseline.carrier.copy(mcc = "311", mnc = "480")),
            ),
        )
        assertTrue(
            store.hasMeaningfulChange(
                baseline.copy(carrier = baseline.carrier.copy(isRoaming = true)),
            ),
        )
        assertTrue(
            store.hasMeaningfulChange(
                baseline.copy(carrier = baseline.carrier.copy(hasCellularService = false)),
            ),
        )
        assertTrue(
            store.hasMeaningfulChange(
                baseline.copy(carrier = baseline.carrier.copy(isAirplaneMode = true)),
            ),
        )
    }

    @Test
    fun `fingerprint changes when hasCellularService or isAirplaneMode changes`() {
        val baseline = baseSnapshot()
        val baselineFp = WidgetStateStore.fingerprint(baseline)

        val noService = baseline.copy(
            carrier = baseline.carrier.copy(hasCellularService = false),
        )
        assertNotEquals(baselineFp, WidgetStateStore.fingerprint(noService))

        val airplaneMode = baseline.copy(
            carrier = baseline.carrier.copy(isAirplaneMode = true),
        )
        assertNotEquals(baselineFp, WidgetStateStore.fingerprint(airplaneMode))
        assertNotEquals(
            WidgetStateStore.fingerprint(noService),
            WidgetStateStore.fingerprint(airplaneMode),
        )
    }

    @Test
    fun `wifi connect, disconnect, ssid, channel, and mlo link changes report meaningful change`() {
        val connected = baseSnapshot()
        store.saveSnapshot(connected)

        assertTrue(
            store.hasMeaningfulChange(
                connected.copy(wifi = WifiStatus(connected = false)),
            ),
        )
        assertTrue(
            store.hasMeaningfulChange(
                connected.copy(wifi = connected.wifi.copy(ssid = "OfficeWiFi")),
            ),
        )
        assertTrue(
            store.hasMeaningfulChange(
                connected.copy(
                    wifi = connected.wifi.copy(
                        frequencyMhz = 5745,
                        channelInfo = WifiChannelInfo(149, "5 GHz"),
                    ),
                ),
            ),
        )
        assertTrue(
            store.hasMeaningfulChange(
                connected.copy(
                    wifi = connected.wifi.copy(
                        mloLinks = connected.wifi.mloLinks + WifiLinkInfo(
                            linkId = 2,
                            channel = 6,
                            band = "2.4 GHz",
                            frequencyMhz = 2437,
                            state = WifiLinkState.IDLE,
                        ),
                    ),
                ),
            ),
        )
        assertTrue(
            store.hasMeaningfulChange(
                connected.copy(
                    wifi = connected.wifi.copy(
                        mloLinks = listOf(
                            WifiLinkInfo(
                                linkId = 0,
                                channel = 36,
                                band = "5 GHz",
                                frequencyMhz = 5180,
                                state = WifiLinkState.IDLE,
                            ),
                            WifiLinkInfo(
                                linkId = 1,
                                channel = 37,
                                band = "6 GHz",
                                frequencyMhz = 6135,
                                state = WifiLinkState.ACTIVE,
                            ),
                        ),
                    ),
                ),
            ),
        )

        store.saveSnapshot(connected.copy(wifi = WifiStatus(connected = false)))
        assertTrue(store.hasMeaningfulChange(connected))
    }

    @Test
    fun `mlo linkId-only renumbering does not report meaningful change`() {
        val baseline = baseSnapshot()
        store.saveSnapshot(baseline)

        val renumbered = baseline.copy(
            wifi = baseline.wifi.copy(
                mloLinks = listOf(
                    WifiLinkInfo(
                        linkId = 9,
                        channel = 37,
                        band = "6 GHz",
                        frequencyMhz = 6135,
                        state = WifiLinkState.ACTIVE,
                    ),
                    WifiLinkInfo(
                        linkId = 4,
                        channel = 36,
                        band = "5 GHz",
                        frequencyMhz = 5180,
                        state = WifiLinkState.ACTIVE,
                    ),
                ),
            ),
        )

        assertFalse(store.hasMeaningfulChange(renumbered))
    }

    @Test
    fun `clear resets saved state so identical snapshot reports meaningful change`() {
        val snapshot = baseSnapshot()
        store.saveSnapshot(snapshot)
        assertFalse(store.hasMeaningfulChange(snapshot))

        store.clear()
        assertTrue(store.hasMeaningfulChange(snapshot))
    }

    private fun baseSnapshot(): NetworkSnapshot = NetworkSnapshot(
        carrier = CarrierIdentity(
            displayName = "T-Mobile",
            mcc = "310",
            mnc = "260",
            isRoaming = false,
            countryIso = "US",
        ),
        wifi = WifiStatus(
            connected = true,
            ssid = "HomeWiFi7",
            frequencyMhz = 5180,
            channelInfo = WifiChannelInfo(36, "5 GHz"),
            mloLinks = listOf(
                WifiLinkInfo(
                    linkId = 0,
                    channel = 36,
                    band = "5 GHz",
                    frequencyMhz = 5180,
                    state = WifiLinkState.ACTIVE,
                ),
                WifiLinkInfo(
                    linkId = 1,
                    channel = 37,
                    band = "6 GHz",
                    frequencyMhz = 6135,
                    state = WifiLinkState.ACTIVE,
                ),
            ),
        ),
    )
}
