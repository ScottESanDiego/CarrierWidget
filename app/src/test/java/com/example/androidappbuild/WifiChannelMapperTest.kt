package com.example.androidappbuild

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.androidappbuild.network.CarrierIdentity
import com.example.androidappbuild.network.NetworkSnapshot
import com.example.androidappbuild.network.WifiChannelInfo
import com.example.androidappbuild.network.WifiChannelMapper
import com.example.androidappbuild.network.WifiLinkInfo
import com.example.androidappbuild.network.WifiLinkState
import com.example.androidappbuild.network.WifiStatus
import com.example.androidappbuild.network.displayLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Tests Wi-Fi channel mapping, SSID cleanup, and the shared widget text resources. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [37], qualifiers = "en-rUS")
class WifiChannelMapperTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `carrier service flags are independent of display name`() {
        assertTrue(CarrierIdentity("No Service").hasCellularService)
        assertTrue(CarrierIdentity("Airplane Mode").hasCellularService)
        assertFalse(CarrierIdentity.noService().hasCellularService)
        assertFalse(CarrierIdentity.airplaneMode().hasCellularService)
        assertTrue(CarrierIdentity.airplaneMode().isAirplaneMode)
        assertEquals("No Service", CarrierIdentity.noService().displayLabel(context))
        assertEquals("Airplane Mode", CarrierIdentity.airplaneMode().displayLabel(context))
    }

    @Test
    fun `maps 2_4 GHz frequencies to channels 1 through 14`() {
        assertEquals(WifiChannelInfo(1, "2.4 GHz"), WifiChannelMapper.fromFrequencyMhz(2412))
        assertEquals(WifiChannelInfo(6, "2.4 GHz"), WifiChannelMapper.fromFrequencyMhz(2437))
        assertEquals(WifiChannelInfo(11, "2.4 GHz"), WifiChannelMapper.fromFrequencyMhz(2462))
        assertEquals(WifiChannelInfo(14, "2.4 GHz"), WifiChannelMapper.fromFrequencyMhz(2484))
    }

    @Test
    fun `maps 5 GHz and 6 GHz frequencies accurately`() {
        assertEquals(WifiChannelInfo(36, "5 GHz"), WifiChannelMapper.fromFrequencyMhz(5180))
        assertEquals(WifiChannelInfo(149, "5 GHz"), WifiChannelMapper.fromFrequencyMhz(5745))
        assertEquals(WifiChannelInfo(2, "6 GHz"), WifiChannelMapper.fromFrequencyMhz(5935))
        assertEquals(WifiChannelInfo(1, "6 GHz"), WifiChannelMapper.fromFrequencyMhz(5955))
        assertEquals(WifiChannelInfo(37, "6 GHz"), WifiChannelMapper.fromFrequencyMhz(6135))
    }

    @Test
    fun `returns null for invalid frequencies`() {
        assertNull(WifiChannelMapper.fromFrequencyMhz(-1))
        assertNull(WifiChannelMapper.fromFrequencyMhz(0))
        assertNull(WifiChannelMapper.fromFrequencyMhz(9000))
    }

    @Test
    fun `cleans quoted and redacted SSIDs`() {
        assertEquals("HomeWiFi", WifiChannelMapper.cleanSsid("\"HomeWiFi\""))
        assertEquals("Office-5G", WifiChannelMapper.cleanSsid("Office-5G"))
        assertNull(WifiChannelMapper.cleanSsid("<unknown ssid>"))
        assertNull(WifiChannelMapper.cleanSsid("\"<unknown ssid>\""))
        assertNull(WifiChannelMapper.cleanSsid("   "))
        assertNull(WifiChannelMapper.cleanSsid(null))
    }

    @Test
    fun `formats overlay text for connected and disconnected Wi-Fi`() {
        assertNull(WifiStatus(connected = false).formatOverlayText(context))
        assertNull(WifiStatus(connected = false).formatOverlayText(context, compact = true))

        val full = WifiStatus(
            connected = true,
            ssid = "HomeWiFi",
            frequencyMhz = 5180,
            channelInfo = WifiChannelInfo(36, "5 GHz"),
        )
        assertEquals("HomeWiFi\n5 GHz: Ch 36", full.formatOverlayText(context))

        val channelOnly = WifiStatus(
            connected = true,
            ssid = null,
            frequencyMhz = null,
            channelInfo = WifiChannelInfo(6, "2.4 GHz"),
        )
        assertEquals("Wi-Fi\n2.4 GHz: Ch 6", channelOnly.formatOverlayText(context))

        val redactedWithFreq = WifiStatus(
            connected = true,
            ssid = null,
            frequencyMhz = 2437,
            channelInfo = WifiChannelInfo(6, "2.4 GHz"),
        )
        assertEquals("Wi-Fi\n2.4 GHz: Ch 6", redactedWithFreq.formatOverlayText(context))

        val freqOnly = WifiStatus(
            connected = true,
            ssid = "GuestNet",
            frequencyMhz = 5935,
            channelInfo = null,
        )
        assertEquals("GuestNet", freqOnly.formatOverlayText(context))

        val ssidOnly = WifiStatus(
            connected = true,
            ssid = "Office-5G",
            frequencyMhz = null,
            channelInfo = null,
        )
        assertEquals("Office-5G", ssidOnly.formatOverlayText(context))

        val minimalConnected = WifiStatus(connected = true)
        assertEquals("Wi-Fi (grant location for SSID)", minimalConnected.formatOverlayText(context))
    }

    @Test
    fun `parses valid and invalid MCC-MNC operator codes`() {
        assertEquals("310" to "260", CarrierIdentity.parseOperatorCode("310260"))
        assertEquals("262" to "01", CarrierIdentity.parseOperatorCode("26201"))
        assertEquals("440" to "10", CarrierIdentity.parseOperatorCode("44010"))

        assertNull(CarrierIdentity.parseOperatorCode("1234"))
        assertNull(CarrierIdentity.parseOperatorCode("3102601"))
        assertNull(CarrierIdentity.parseOperatorCode("abcde"))
        assertNull(CarrierIdentity.parseOperatorCode(""))
        assertNull(CarrierIdentity.parseOperatorCode(null))
    }

    @Test
    fun `formats mccMnc and formattedMccMnc when both parts are non-blank`() {
        val full = CarrierIdentity(
            displayName = "T-Mobile",
            mcc = "310",
            mnc = "260",
            isRoaming = false,
            countryIso = "US",
        )
        assertEquals("310260", full.mccMnc)
        assertEquals("310-260", full.formattedMccMnc)

        val missingMnc = CarrierIdentity(displayName = "Unknown", mcc = "310", mnc = null)
        assertNull(missingMnc.mccMnc)
        assertNull(missingMnc.formattedMccMnc)

        val blankMcc = CarrierIdentity(displayName = "Unknown", mcc = "  ", mnc = "01")
        assertNull(blankMcc.mccMnc)
        assertNull(blankMcc.formattedMccMnc)
    }

    @Test
    fun `preserves NetworkSnapshot secondary constructor compatibility`() {
        val wifi = WifiStatus(connected = true, ssid = "HomeWiFi")
        val snapshot = NetworkSnapshot("Verizon", wifi)

        assertEquals("Verizon", snapshot.carrierName)
        assertEquals("Verizon", snapshot.carrier.displayName)
        assertNull(snapshot.carrier.mcc)
        assertNull(snapshot.carrier.mnc)
        assertFalse(snapshot.carrier.isRoaming)
        assertNull(snapshot.carrier.countryIso)
        assertEquals(wifi, snapshot.wifi)
    }

    @Test
    fun `maps channel and band back to frequency MHz`() {
        assertEquals(2412, WifiChannelMapper.toFrequencyMhz(1, "2.4 GHz"))
        assertEquals(2437, WifiChannelMapper.toFrequencyMhz(6, "2.4 GHz"))
        assertEquals(2462, WifiChannelMapper.toFrequencyMhz(11, "2.4 GHz"))
        assertEquals(2484, WifiChannelMapper.toFrequencyMhz(14, "2.4 GHz"))

        assertEquals(5180, WifiChannelMapper.toFrequencyMhz(36, "5 GHz"))
        assertEquals(5745, WifiChannelMapper.toFrequencyMhz(149, "5 GHz"))

        assertEquals(5935, WifiChannelMapper.toFrequencyMhz(2, "6 GHz"))
        assertEquals(5955, WifiChannelMapper.toFrequencyMhz(1, "6 GHz"))
        assertEquals(6135, WifiChannelMapper.toFrequencyMhz(37, "6 GHz"))

        assertNull(WifiChannelMapper.toFrequencyMhz(0, "2.4 GHz"))
        assertNull(WifiChannelMapper.toFrequencyMhz(15, "2.4 GHz"))
        assertNull(WifiChannelMapper.toFrequencyMhz(31, "5 GHz"))
        assertNull(WifiChannelMapper.toFrequencyMhz(178, "5 GHz"))
        assertNull(WifiChannelMapper.toFrequencyMhz(0, "6 GHz"))
        assertNull(WifiChannelMapper.toFrequencyMhz(234, "6 GHz"))
        assertNull(WifiChannelMapper.toFrequencyMhz(1, "60 GHz"))
        assertNull(WifiChannelMapper.toFrequencyMhz(36, "Unknown"))
    }

    @Test
    fun `maps ScanResult band constants and short band labels`() {
        assertEquals("2.4 GHz", WifiChannelMapper.bandLabelFromScanResultBand(1))
        assertEquals("5 GHz", WifiChannelMapper.bandLabelFromScanResultBand(2))
        assertEquals("6 GHz", WifiChannelMapper.bandLabelFromScanResultBand(8))
        assertEquals("60 GHz", WifiChannelMapper.bandLabelFromScanResultBand(16))
        assertNull(WifiChannelMapper.bandLabelFromScanResultBand(0))
        assertNull(WifiChannelMapper.bandLabelFromScanResultBand(4))

        assertEquals("2.4G", WifiChannelMapper.shortBandLabel("2.4 GHz"))
        assertEquals("5G", WifiChannelMapper.shortBandLabel("5 GHz"))
        assertEquals("6G", WifiChannelMapper.shortBandLabel("6 GHz"))
        assertEquals("60G", WifiChannelMapper.shortBandLabel("60 GHz"))
        assertEquals("900 MHz", WifiChannelMapper.shortBandLabel("900 MHz"))
    }

    @Test
    fun `formats WifiLinkInfo lines in standard and compact modes`() {
        val active5G = WifiLinkInfo(linkId = 0, channel = 36, band = "5 GHz", state = WifiLinkState.ACTIVE)
        val idle2G = WifiLinkInfo(linkId = 1, channel = 6, band = "2.4 GHz", state = WifiLinkState.IDLE)
        val noFreq60G = WifiLinkInfo(linkId = 2, channel = 1, band = "60 GHz", state = WifiLinkState.ACTIVE)

        assertEquals("5 GHz: Ch 36", active5G.formatLine(context))
        assertEquals("5G: Ch 36", active5G.formatLine(context, compact = true))

        assertEquals("2.4 GHz: Ch 6 (idle)", idle2G.formatLine(context))
        assertEquals("2.4G: Ch 6 (idle)", idle2G.formatLine(context, compact = true))

        assertEquals("60 GHz: Ch 1", noFreq60G.formatLine(context))
        assertEquals("60G: Ch 1", noFreq60G.formatLine(context, compact = true))
    }

    @Test
    fun `formats single-link Wi-Fi in standard and compact modes without frequency`() {
        val single2G = WifiStatus(
            connected = true,
            ssid = "MyWiFi",
            frequencyMhz = 2437,
            channelInfo = WifiChannelInfo(6, "2.4 GHz"),
        )
        val standard = single2G.formatOverlayText(context)
        val compact = single2G.formatOverlayText(context, compact = true)

        assertEquals("MyWiFi\n2.4 GHz: Ch 6", standard)
        assertEquals("MyWiFi\n2.4G: Ch 6", compact)
        assertFalse(standard.orEmpty().contains("MHz"))
        assertFalse(compact.orEmpty().contains("MHz"))
    }

    @Test
    fun `formats 2-link 5 GHz and 6 GHz MLO overlay text`() {
        val mlo2Link = WifiStatus(
            connected = true,
            ssid = "HomeWiFi",
            mloLinks = listOf(
                WifiLinkInfo(linkId = 1, channel = 37, band = "6 GHz", state = WifiLinkState.ACTIVE),
                WifiLinkInfo(linkId = 0, channel = 36, band = "5 GHz", state = WifiLinkState.ACTIVE),
            ),
        )
        assertTrue(mlo2Link.isMlo)
        assertEquals(
            "HomeWiFi\n5 GHz: Ch 36\n6 GHz: Ch 37",
            mlo2Link.formatOverlayText(context),
        )

        val redactedMlo = mlo2Link.copy(ssid = null)
        assertEquals(
            "Wi-Fi\n5 GHz: Ch 36\n6 GHz: Ch 37",
            redactedMlo.formatOverlayText(context),
        )
    }

    @Test
    fun `formats 3-link mixed active and idle MLO overlay text in standard and compact modes`() {
        val mlo3Link = WifiStatus(
            connected = true,
            ssid = "MyWiFi",
            mloLinks = listOf(
                WifiLinkInfo(linkId = 0, channel = 6, band = "2.4 GHz", state = WifiLinkState.IDLE),
                WifiLinkInfo(linkId = 2, channel = 37, band = "6 GHz", state = WifiLinkState.ACTIVE),
                WifiLinkInfo(linkId = 1, channel = 36, band = "5 GHz", state = WifiLinkState.ACTIVE),
                WifiLinkInfo(linkId = 3, channel = 149, band = "5 GHz", state = WifiLinkState.UNASSOCIATED),
            ),
        )
        assertTrue(mlo3Link.isMlo)
        assertEquals(3, mlo3Link.displayMloLinks.size)

        val standard = mlo3Link.formatOverlayText(context)
        val compact = mlo3Link.formatOverlayText(context, compact = true)
        assertEquals(
            "MyWiFi\n5 GHz: Ch 36\n6 GHz: Ch 37\n2.4 GHz: Ch 6 (idle)",
            standard,
        )
        assertEquals(
            "MyWiFi\n5G: Ch 36\n6G: Ch 37\n2.4G: Ch 6 (idle)",
            compact,
        )
        assertFalse(standard.orEmpty().contains("(MLO)"))
        assertFalse(standard.orEmpty().contains("MHz"))
        assertFalse(compact.orEmpty().contains("(MLO)"))
        assertFalse(compact.orEmpty().contains("MHz"))
    }

    @Test
    fun `falls back to single-link formatting when fewer than 2 associated MLO links exist`() {
        val singleMloLink = WifiStatus(
            connected = true,
            ssid = "HomeWiFi",
            frequencyMhz = 5180,
            channelInfo = WifiChannelInfo(36, "5 GHz"),
            mloLinks = listOf(
                WifiLinkInfo(linkId = 0, channel = 36, band = "5 GHz", state = WifiLinkState.ACTIVE),
            ),
        )
        assertFalse(singleMloLink.isMlo)
        assertEquals("HomeWiFi\n5 GHz: Ch 36", singleMloLink.formatOverlayText(context))
        assertEquals("HomeWiFi\n5G: Ch 36", singleMloLink.formatOverlayText(context, compact = true))

        val nonMloCompactNoSsid = WifiStatus(
            connected = true,
            ssid = null,
            frequencyMhz = 5955,
            channelInfo = WifiChannelInfo(1, "6 GHz"),
        )
        assertFalse(nonMloCompactNoSsid.isMlo)
        assertEquals("Wi-Fi\n6G: Ch 1", nonMloCompactNoSsid.formatOverlayText(context, compact = true))
    }
}
