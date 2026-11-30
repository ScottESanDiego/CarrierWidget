package com.example.androidappbuild

import android.app.job.JobScheduler
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.ConnectivityManager
import android.os.Bundle
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.androidappbuild.logo.ProviderLogoCache
import com.example.androidappbuild.network.CarrierIdentity
import com.example.androidappbuild.network.NetworkSnapshot
import com.example.androidappbuild.network.WifiChannelInfo
import com.example.androidappbuild.network.WifiLinkInfo
import com.example.androidappbuild.network.WifiLinkState
import com.example.androidappbuild.network.WifiStatus
import com.example.androidappbuild.widget.CarrierWidgetProvider
import com.example.androidappbuild.widget.WidgetNetworkMonitor
import com.example.androidappbuild.widget.WidgetPreferences
import com.example.androidappbuild.widget.WidgetRefreshJobService
import com.example.androidappbuild.widget.WidgetRefreshReceiver
import com.example.androidappbuild.widget.WidgetRefreshScheduler
import com.example.androidappbuild.widget.WidgetSettings
import com.example.androidappbuild.widget.WidgetStateStore
import com.example.androidappbuild.widget.WidgetUpdateEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executor

/**
 * Verifies [CarrierWidgetProvider] RemoteViews inflation: transparent root, translucent logo,
 * plain-text carrier name overlay above multi-line Wi-Fi SSID + channel + frequency MHz overlay.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [37])
class CarrierWidgetProviderTest {

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `widget displays transparent background, provider name above multi-line Wi-Fi overlay when connected`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val carrier = CarrierIdentity("T-Mobile", "310", "260", false, "US", mobileNetworkType = "5G")
        val logo = ProviderLogoCache(context).getImmediate(carrier).bitmap
        val snapshot = NetworkSnapshot(
            carrier = carrier,
            wifi = WifiStatus(
                connected = true,
                ssid = "MyHomeWiFi",
                frequencyMhz = 5180,
                channelInfo = WifiChannelInfo(36, "5 GHz"),
            ),
        )

        val remoteViews = CarrierWidgetProvider.buildRemoteViews(context, snapshot, logo)
        val container = FrameLayout(context)
        val inflated = remoteViews.apply(context, container)

        val rootBg = inflated.background
        if (rootBg is ColorDrawable) {
            assertEquals(Color.TRANSPARENT, rootBg.color)
        }

        val logoView = inflated.findViewById<ImageView>(R.id.widget_logo)
        assertNotNull(logoView.drawable)

        val overlay = inflated.findViewById<LinearLayout>(R.id.widget_overlay)
        assertEquals(LinearLayout.VERTICAL, overlay.orientation)

        val carrierText = inflated.findViewById<TextView>(R.id.widget_carrier_name)
        assertEquals("T-Mobile", carrierText.text.toString())
        assertEquals(2, carrierText.maxLines)
        val expectedCarrierPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            16f,
            context.resources.displayMetrics,
        )
        assertEquals(expectedCarrierPx, carrierText.textSize, 0.01f)

        val wifiText = inflated.findViewById<TextView>(R.id.widget_wifi_info)
        assertEquals(View.VISIBLE, wifiText.visibility)
        assertEquals(5, wifiText.maxLines)
        assertEquals("MyHomeWiFi\n5 GHz: Ch 36", wifiText.text.toString())
        val expectedWifiPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            14f,
            context.resources.displayMetrics,
        )
        assertEquals(expectedWifiPx, wifiText.textSize, 0.01f)
        assertMatchingNameStyle(carrierText, wifiText, "MyHomeWiFi")

        val mobileType = inflated.findViewById<TextView>(R.id.widget_mobile_network_type)
        assertEquals(View.VISIBLE, mobileType.visibility)
        assertEquals("5G", mobileType.text.toString())
        assertEquals(expectedWifiPx, mobileType.textSize, 0.01f)
        assertEquals(Typeface.NORMAL, mobileType.typeface.style)
        assertTrue(overlay.indexOfChild(carrierText) < overlay.indexOfChild(mobileType))
        assertTrue(overlay.indexOfChild(mobileType) < overlay.indexOfChild(wifiText))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `widget scales carrier and Wi-Fi overlay text down in compact 1x1 mode`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val carrier = CarrierIdentity("T-Mobile", "310", "260", false, "US")
        val logo = ProviderLogoCache(context).getImmediate(carrier).bitmap
        val snapshot = NetworkSnapshot(
            carrier = carrier,
            wifi = WifiStatus(
                connected = true,
                ssid = "MyHomeWiFi",
                frequencyMhz = 5180,
                channelInfo = WifiChannelInfo(36, "5 GHz"),
            ),
        )
        val compactOptions = Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 56)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 56)
        }

        val remoteViews = CarrierWidgetProvider.buildRemoteViews(context, snapshot, logo, compactOptions)
        val inflated = remoteViews.apply(context, FrameLayout(context))

        val carrierText = inflated.findViewById<TextView>(R.id.widget_carrier_name)
        val wifiText = inflated.findViewById<TextView>(R.id.widget_wifi_info)

        val expectedCompactCarrierPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            13f,
            context.resources.displayMetrics,
        )
        val expectedCompactWifiPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            11f,
            context.resources.displayMetrics,
        )
        assertEquals(expectedCompactCarrierPx, carrierText.textSize, 0.01f)
        assertEquals(expectedCompactWifiPx, wifiText.textSize, 0.01f)
        assertMatchingNameStyle(carrierText, wifiText, "MyHomeWiFi")
        assertEquals(View.GONE, inflated.findViewById<TextView>(R.id.widget_mobile_network_type).visibility)
    }

    @Test
    fun `widget hides Wi-Fi overlay when Wi-Fi is disconnected`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val carrier = CarrierIdentity("Verizon", "311", "480", false, "US")
        val logo = ProviderLogoCache(context).getImmediate(carrier).bitmap
        val snapshot = NetworkSnapshot(
            carrier = carrier,
            wifi = WifiStatus(connected = false),
        )

        val remoteViews = CarrierWidgetProvider.buildRemoteViews(context, snapshot, logo)
        val inflated = remoteViews.apply(context, FrameLayout(context))

        val carrierView = inflated.findViewById<TextView>(R.id.widget_carrier_name)
        assertEquals(View.VISIBLE, carrierView.visibility)
        assertEquals("Verizon", carrierView.text.toString())
        assertEquals(
            View.GONE,
            inflated.findViewById<TextView>(R.id.widget_wifi_info).visibility,
        )
    }

    @Test
    fun `widget hides carrier overlay when cellular service is unavailable`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val carrier = CarrierIdentity("No Service", hasCellularService = false, isAirplaneMode = false)
        val logo = ProviderLogoCache(context).getImmediate(carrier).bitmap
        val snapshot = NetworkSnapshot(
            carrier = carrier,
            wifi = WifiStatus(
                connected = true,
                ssid = "MyHomeWiFi",
                frequencyMhz = 5180,
                channelInfo = WifiChannelInfo(36, "5 GHz"),
            ),
        )

        val remoteViews = CarrierWidgetProvider.buildRemoteViews(context, snapshot, logo)
        val inflated = remoteViews.apply(context, FrameLayout(context))

        assertEquals(
            View.GONE,
            inflated.findViewById<TextView>(R.id.widget_carrier_name).visibility,
        )
        val wifiText = inflated.findViewById<TextView>(R.id.widget_wifi_info)
        assertEquals(View.VISIBLE, wifiText.visibility)
        assertEquals("MyHomeWiFi\n5 GHz: Ch 36", wifiText.text.toString())
    }

    @Test
    fun `widget hides carrier overlay when airplane mode is active`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val carrier = CarrierIdentity("Airplane Mode", hasCellularService = false, isAirplaneMode = true)
        val logo = ProviderLogoCache(context).getImmediate(carrier).bitmap
        val snapshot = NetworkSnapshot(
            carrier = carrier,
            wifi = WifiStatus(connected = false),
        )

        val remoteViews = CarrierWidgetProvider.buildRemoteViews(context, snapshot, logo)
        val inflated = remoteViews.apply(context, FrameLayout(context))

        assertEquals(
            View.GONE,
            inflated.findViewById<TextView>(R.id.widget_carrier_name).visibility,
        )
        assertEquals(
            View.GONE,
            inflated.findViewById<TextView>(R.id.widget_wifi_info).visibility,
        )
    }

    @Test
    fun `widget displays 2-link Wi-Fi 7 MLO overlay at 14sp in standard 2x2 mode`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val carrier = CarrierIdentity("T-Mobile", "310", "260", false, "US")
        val logo = ProviderLogoCache(context).getImmediate(carrier).bitmap
        val snapshot = NetworkSnapshot(
            carrier = carrier,
            wifi = WifiStatus(
                connected = true,
                ssid = "HomeWiFi7",
                frequencyMhz = 5180,
                channelInfo = WifiChannelInfo(36, "5 GHz"),
                mloLinks = listOf(
                    WifiLinkInfo(linkId = 0, channel = 36, band = "5 GHz", frequencyMhz = 5180, state = WifiLinkState.ACTIVE),
                    WifiLinkInfo(linkId = 1, channel = 37, band = "6 GHz", frequencyMhz = 6135, state = WifiLinkState.ACTIVE),
                ),
            ),
        )

        val remoteViews = CarrierWidgetProvider.buildRemoteViews(context, snapshot, logo)
        val inflated = remoteViews.apply(context, FrameLayout(context))
        val wifiText = inflated.findViewById<TextView>(R.id.widget_wifi_info)

        assertEquals(View.VISIBLE, wifiText.visibility)
        val renderedText = wifiText.text.toString()
        assertEquals(
            "HomeWiFi7\n5 GHz: Ch 36\n6 GHz: Ch 37",
            renderedText,
        )
        assertFalse(renderedText.contains("(MLO)"))
        assertFalse(renderedText.contains("MHz"))
        val expectedWifiPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            14f,
            context.resources.displayMetrics,
        )
        assertEquals(expectedWifiPx, wifiText.textSize, 0.01f)
    }

    @Test
    fun `widget displays compact 2-link Wi-Fi 7 MLO overlay at 10sp in 1x1 mode`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val carrier = CarrierIdentity("T-Mobile", "310", "260", false, "US")
        val logo = ProviderLogoCache(context).getImmediate(carrier).bitmap
        val snapshot = NetworkSnapshot(
            carrier = carrier,
            wifi = WifiStatus(
                connected = true,
                ssid = "HomeWiFi7",
                frequencyMhz = 5180,
                channelInfo = WifiChannelInfo(36, "5 GHz"),
                mloLinks = listOf(
                    WifiLinkInfo(linkId = 0, channel = 36, band = "5 GHz", frequencyMhz = 5180, state = WifiLinkState.ACTIVE),
                    WifiLinkInfo(linkId = 1, channel = 37, band = "6 GHz", frequencyMhz = 6135, state = WifiLinkState.ACTIVE),
                ),
            ),
        )
        val compactOptions = Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 56)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 56)
        }

        val remoteViews = CarrierWidgetProvider.buildRemoteViews(context, snapshot, logo, compactOptions)
        val inflated = remoteViews.apply(context, FrameLayout(context))
        val wifiText = inflated.findViewById<TextView>(R.id.widget_wifi_info)

        assertEquals(
            "HomeWiFi7\n5G: Ch 36\n6G: Ch 37",
            wifiText.text.toString(),
        )
        val expectedCompactWifiPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            11f,
            context.resources.displayMetrics,
        )
        assertEquals(expectedCompactWifiPx, wifiText.textSize, 0.01f)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `widget scales 3-link Wi-Fi 7 MLO details while matching the SSID to the carrier name`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val carrier = CarrierIdentity("T-Mobile", "310", "260", false, "US")
        val logo = ProviderLogoCache(context).getImmediate(carrier).bitmap
        val snapshot = NetworkSnapshot(
            carrier = carrier,
            wifi = WifiStatus(
                connected = true,
                ssid = "HomeWiFi7",
                frequencyMhz = 5180,
                channelInfo = WifiChannelInfo(36, "5 GHz"),
                mloLinks = listOf(
                    WifiLinkInfo(linkId = 0, channel = 36, band = "5 GHz", frequencyMhz = 5180, state = WifiLinkState.ACTIVE),
                    WifiLinkInfo(linkId = 1, channel = 37, band = "6 GHz", frequencyMhz = 6135, state = WifiLinkState.ACTIVE),
                    WifiLinkInfo(linkId = 2, channel = 6, band = "2.4 GHz", frequencyMhz = 2437, state = WifiLinkState.IDLE),
                ),
            ),
        )

        val standardInflated = CarrierWidgetProvider.buildRemoteViews(context, snapshot, logo)
            .apply(context, FrameLayout(context))
        val standardWifiText = standardInflated.findViewById<TextView>(R.id.widget_wifi_info)
        val expectedStandardPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            12.5f,
            context.resources.displayMetrics,
        )
        assertEquals(expectedStandardPx, standardWifiText.textSize, 0.01f)
        assertMatchingNameStyle(
            standardInflated.findViewById(R.id.widget_carrier_name), standardWifiText, "HomeWiFi7",
        )

        val compactOptions = Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 56)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 56)
        }
        val compactInflated = CarrierWidgetProvider.buildRemoteViews(context, snapshot, logo, compactOptions)
            .apply(context, FrameLayout(context))
        val compactWifiText = compactInflated.findViewById<TextView>(R.id.widget_wifi_info)
        val expectedCompactPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            10f,
            context.resources.displayMetrics,
        )
        assertEquals(expectedCompactPx, compactWifiText.textSize, 0.01f)
        assertMatchingNameStyle(
            compactInflated.findViewById(R.id.widget_carrier_name), compactWifiText, "HomeWiFi7",
        )
    }

    private fun assertMatchingNameStyle(carrier: TextView, wifi: TextView, ssid: String) {
        assertEquals(Typeface.BOLD, carrier.typeface.style)
        assertEquals(Typeface.NORMAL, wifi.typeface.style)
        val text = wifi.text as Spanned
        val bold = text.getSpans(0, text.length, StyleSpan::class.java).single()
        val size = text.getSpans(0, text.length, RelativeSizeSpan::class.java).single()
        assertEquals(Typeface.BOLD, bold.style)
        for (span in listOf(bold, size)) {
            assertEquals(0, text.getSpanStart(span))
            assertEquals(ssid.length, text.getSpanEnd(span))
        }
        assertEquals(carrier.textSize, wifi.textSize * size.sizeChange, 0.01f)
    }

    @Test
    fun `shouldUpdateForSnapshot skips unchanged state unless forced or meaningful field changes`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val stateStore = WidgetStateStore(context)
        stateStore.clear()
        try {
            val baseline = NetworkSnapshot(
                carrier = CarrierIdentity("T-Mobile", "310", "260", false, "US"),
                wifi = WifiStatus(
                    connected = true,
                    ssid = "HomeWiFi7",
                    frequencyMhz = 5180,
                    channelInfo = WifiChannelInfo(36, "5 GHz"),
                    mloLinks = listOf(
                        WifiLinkInfo(linkId = 0, channel = 36, band = "5 GHz", frequencyMhz = 5180, state = WifiLinkState.ACTIVE),
                        WifiLinkInfo(linkId = 1, channel = 37, band = "6 GHz", frequencyMhz = 6135, state = WifiLinkState.ACTIVE),
                    ),
                ),
            )
            stateStore.saveSnapshot(baseline)

            assertFalse(WidgetUpdateEngine.shouldUpdateForSnapshot(stateStore, baseline, force = false))
            assertTrue(WidgetUpdateEngine.shouldUpdateForSnapshot(stateStore, baseline, force = true))

            val carrierChanged = baseline.copy(
                carrier = baseline.carrier.copy(displayName = "Verizon", mcc = "311", mnc = "480"),
            )
            assertTrue(WidgetUpdateEngine.shouldUpdateForSnapshot(stateStore, carrierChanged, force = false))

            val ssidChanged = baseline.copy(
                wifi = baseline.wifi.copy(ssid = "OfficeWiFi"),
            )
            assertTrue(WidgetUpdateEngine.shouldUpdateForSnapshot(stateStore, ssidChanged, force = false))

            val channelChanged = baseline.copy(
                wifi = baseline.wifi.copy(
                    frequencyMhz = 5745,
                    channelInfo = WifiChannelInfo(149, "5 GHz"),
                ),
            )
            assertTrue(WidgetUpdateEngine.shouldUpdateForSnapshot(stateStore, channelChanged, force = false))

            val mloChanged = baseline.copy(
                wifi = baseline.wifi.copy(
                    mloLinks = baseline.wifi.mloLinks + WifiLinkInfo(
                        linkId = 2,
                        channel = 6,
                        band = "2.4 GHz",
                        frequencyMhz = 2437,
                        state = WifiLinkState.IDLE,
                    ),
                ),
            )
            assertTrue(WidgetUpdateEngine.shouldUpdateForSnapshot(stateStore, mloChanged, force = false))
        } finally {
            stateStore.clear()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `unchanged widget retries expired logo without publishing the same views`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var now = 1_000L
        val cache = ProviderLogoCache(context, clock = { now }, fallbackTtlMs = 100L)
        val store = WidgetStateStore(context)
        val carrier = CarrierIdentity("Carrier One")
        val snapshot = NetworkSnapshot(carrier, WifiStatus(connected = false))
        val settings = WidgetSettings()
        var lookupCount = 0
        var renderCount = 0
        val engine = WidgetUpdateEngine { _, selected ->
            if (cache.needsRemoteRefresh(cache.cacheKeyFor(selected))) lookupCount++
        }

        cache.clearCache()
        try {
            cache.markRemoteNotFound(carrier)
            val revision = cache.getImmediate(carrier).artworkRevision
            store.saveRenderedSnapshot(snapshot, settings, revision)
            engine.applySnapshot(context, snapshot, settings, false) { renderCount++ }
            assertEquals(0, lookupCount)
            assertEquals(0, renderCount)

            now += 100L
            engine.applySnapshot(context, snapshot, settings, false) { renderCount++ }
            assertEquals(1, lookupCount)
            assertEquals(0, renderCount)
        } finally {
            cache.clearCache()
            store.clear()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `maintenance publishes previously downloaded artwork once using the current carrier key`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cache = ProviderLogoCache(context)
        val store = WidgetStateStore(context)
        val carrier = CarrierIdentity("Carrier One")
        val activeSim = CarrierIdentity("Sim Carrier")
        val snapshot = NetworkSnapshot(carrier, WifiStatus(connected = false), simCarrier = activeSim)
        val settings = WidgetSettings(useSimProviderForIcon = true)
        val engine = WidgetUpdateEngine { _, _ -> }
        val renders = mutableListOf<Bitmap>()
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        try {
            val original = cache.getImmediate(activeSim)
            store.saveRenderedSnapshot(snapshot, settings, original.artworkRevision)
            cache.storeRemoteLogo(carrier, image, "https://example.test/other.png")
            engine.applySnapshot(context, snapshot, settings, false) { renders.add(it) }
            assertTrue(renders.isEmpty())

            val downloaded = cache.storeRemoteLogo(activeSim, image, "https://example.test/current.png")
            // No download-completion callback arrives, as when the process stopped after committing the PNG.
            engine.applySnapshot(context, snapshot, settings, false) { renders.add(it) }
            engine.applySnapshot(context, snapshot, settings, false) { renders.add(it) }
            assertSame(downloaded.bitmap, renders.single())
        } finally {
            image.recycle()
            cache.clearCache()
            store.clear()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `maintenance notices a replacement PNG even when interrupted before the metadata rename`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cache = ProviderLogoCache(context)
        val store = WidgetStateStore(context)
        val carrier = CarrierIdentity("Interrupted Download")
        val snapshot = NetworkSnapshot(carrier, WifiStatus(connected = false))
        val settings = WidgetSettings()
        val engine = WidgetUpdateEngine { _, _ -> }
        val image = Bitmap.createBitmap(360, 360, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val renders = mutableListOf<Bitmap>()
        try {
            val original = cache.getImmediate(carrier)
            store.saveRenderedSnapshot(snapshot, settings, original.artworkRevision)
            // Age out the in-process bitmap while leaving the original disk entry intact.
            repeat(10) { cache.getImmediate(CarrierIdentity("Eviction Carrier $it")) }
            val meta = File(original.diskFile.parentFile, "${original.diskFile.nameWithoutExtension}.meta")
            val oldSidecar = meta.readText()
            val replacement = File(original.diskFile.parentFile, "interrupted-download.tmp")
            replacement.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            Files.move(
                replacement.toPath(),
                original.diskFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            assertEquals(oldSidecar, meta.readText())
            assertFalse(original.artworkRevision == ProviderLogoCache(context).artworkRevision(original.cacheKey))

            engine.applySnapshot(context, snapshot, settings, false) { renders.add(it) }
            engine.applySnapshot(context, snapshot, settings, false) { renders.add(it) }
            assertEquals(Color.BLUE, renders.single().getPixel(180, 180))
        } finally {
            image.recycle()
            cache.clearCache()
            store.clear()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `one widget resize preserves the revision pending for other widget instances`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cache = ProviderLogoCache(context)
        val store = WidgetStateStore(context)
        val carrier = CarrierIdentity("Carrier One")
        val snapshot = NetworkSnapshot(carrier, WifiStatus(connected = false))
        val settings = WidgetSettings()
        val engine = WidgetUpdateEngine { _, _ -> }
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        var renderCount = 0
        try {
            val original = cache.getImmediate(carrier)
            store.saveRenderedSnapshot(snapshot, settings, original.artworkRevision)
            cache.storeRemoteLogo(carrier, image, "https://example.test/logo.png")
            engine.applySnapshot(context, snapshot, settings, force = true, publishesAllWidgets = false) {
                renderCount++
            }
            engine.applySnapshot(context, snapshot, settings, force = false) { renderCount++ }
            engine.applySnapshot(context, snapshot, settings, force = false) { renderCount++ }
            assertEquals(2, renderCount)
        } finally {
            image.recycle()
            cache.clearCache()
            store.clear()
        }
    }

    @Test
    fun `private network receiver schedules debounced job only when a widget is registered`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val jobScheduler = context.getSystemService(JobScheduler::class.java)!!
        val provider = CarrierWidgetProvider()
        jobScheduler.cancelAll()

        WidgetRefreshReceiver().onReceive(context, Intent(WidgetNetworkMonitor.ACTION_NETWORK_EVENT))
        assertNull(jobScheduler.getPendingJob(WidgetRefreshScheduler.REFRESH_JOB_ID))

        val shadowAppWidgetManager = Shadows.shadowOf(AppWidgetManager.getInstance(context))
        shadowAppWidgetManager.createWidget(CarrierWidgetProvider::class.java, R.layout.widget_carrier_status)
        jobScheduler.cancelAll()

        WidgetRefreshReceiver().onReceive(context, Intent(WidgetNetworkMonitor.ACTION_NETWORK_EVENT))

        val job = jobScheduler.getPendingJob(WidgetRefreshScheduler.REFRESH_JOB_ID)
        assertNotNull(job)
        assertEquals(ComponentName(context, WidgetRefreshJobService::class.java), job!!.service)
        assertEquals(WidgetRefreshScheduler.DEBOUNCE_MIN_LATENCY_MS, job.minLatencyMillis)
        assertEquals(WidgetRefreshScheduler.DEBOUNCE_OVERRIDE_DEADLINE_MS, job.maxExecutionDelayMillis)

        val stateStore = WidgetStateStore(context)
        stateStore.saveSnapshot(NetworkSnapshot("T-Mobile", WifiStatus(connected = false)))
        provider.onDisabled(context)
        assertNull(jobScheduler.getPendingJob(WidgetRefreshScheduler.REFRESH_JOB_ID))
        assertTrue(stateStore.hasMeaningfulChange(NetworkSnapshot("T-Mobile", WifiStatus(connected = false))))
    }

    @Test
    fun `adding a widget and rebooting start one maintenance job and last removal cancels the chain`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val jobScheduler = context.getSystemService(JobScheduler::class.java)!!
        val provider = CarrierWidgetProvider()
        val firstJobId = WidgetRefreshScheduler.MAINTENANCE_JOB_ID
        val alternateJobId = WidgetRefreshScheduler.MAINTENANCE_ALTERNATE_JOB_ID
        jobScheduler.cancelAll()

        provider.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(jobScheduler.getPendingJob(firstJobId))

        val shadowAppWidgetManager = Shadows.shadowOf(AppWidgetManager.getInstance(context))
        shadowAppWidgetManager.createWidget(CarrierWidgetProvider::class.java, R.layout.widget_carrier_status)
        assertNotNull(jobScheduler.getPendingJob(firstJobId))

        jobScheduler.cancelAll()
        provider.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNotNull(jobScheduler.getPendingJob(firstJobId))
        assertNull(jobScheduler.getPendingJob(alternateJobId))
        assertNotNull(jobScheduler.getPendingJob(WidgetRefreshScheduler.AIRPLANE_MODE_JOB_ID))

        assertTrue(WidgetRefreshScheduler.scheduleNextMaintenance(context, firstJobId))
        assertNotNull(jobScheduler.getPendingJob(alternateJobId))
        provider.onDisabled(context)
        assertNull(jobScheduler.getPendingJob(firstJobId))
        assertNull(jobScheduler.getPendingJob(alternateJobId))
        assertNull(jobScheduler.getPendingJob(WidgetRefreshScheduler.AIRPLANE_MODE_JOB_ID))
    }

    @Test
    fun `a queued resize for an unbound widget cannot restart monitoring`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val connectivity = Shadows.shadowOf(context.getSystemService(ConnectivityManager::class.java)!!)
        val pendingUpdates = mutableListOf<Runnable>()
        var completed = false
        val engine = WidgetUpdateEngine(executor = Executor { pendingUpdates.add(it) }) { _, _ ->
            error("A removed widget must not request artwork")
        }
        engine.enqueue(context, force = true, widgetIds = intArrayOf(123), onComplete = { completed = true })

        CarrierWidgetProvider().onDisabled(context)
        pendingUpdates.single().run()

        assertTrue(completed)
        assertTrue(connectivity.networkCallbacks.isEmpty())
        assertTrue(connectivity.networkCallbackPendingIntents.isEmpty())
    }

    @Test
    fun `tap repairs missing maintenance only when a widget is bound`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val jobScheduler = context.getSystemService(JobScheduler::class.java)!!
        val provider = CarrierWidgetProvider()
        val refresh = Intent(CarrierWidgetProvider.ACTION_REFRESH)
        jobScheduler.cancelAll()

        provider.onDisabled(context)
        WidgetRefreshReceiver().onReceive(context, refresh)
        CarrierWidgetProvider.refreshAllWidgets(context)
        assertFalse(jobScheduler.allPendingJobs.any { WidgetRefreshScheduler.isMaintenanceJob(it.id) })

        val shadowAppWidgetManager = Shadows.shadowOf(AppWidgetManager.getInstance(context))
        shadowAppWidgetManager.createWidget(CarrierWidgetProvider::class.java, R.layout.widget_carrier_status)
        WidgetRefreshScheduler.cancelMaintenance(context)
        WidgetRefreshReceiver().onReceive(context, refresh)
        WidgetRefreshReceiver().onReceive(context, refresh)

        val maintenanceJobs = jobScheduler.allPendingJobs.filter { WidgetRefreshScheduler.isMaintenanceJob(it.id) }
        assertEquals(listOf(WidgetRefreshScheduler.MAINTENANCE_JOB_ID), maintenanceJobs.map { it.id })
    }

    @Test
    fun `widget preferences persist toggles and iconCarrier selects SIM or network carrier appropriately`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = WidgetPreferences(context)
        prefs.isGrayscaleIcon = false
        prefs.useSimProviderForIcon = false

        assertEquals(WidgetSettings(isGrayscaleIcon = false, useSimProviderForIcon = false), prefs.getSettings())

        prefs.isGrayscaleIcon = true
        prefs.useSimProviderForIcon = true
        val reloaded = WidgetPreferences(context)
        assertTrue(reloaded.isGrayscaleIcon)
        assertTrue(reloaded.useSimProviderForIcon)
        assertEquals(WidgetSettings(isGrayscaleIcon = true, useSimProviderForIcon = true), reloaded.getSettings())

        val networkCarrier = CarrierIdentity("AT&T", "310", "410", false, "US")
        val simCarrier = CarrierIdentity("Google Fi", "310", "260", false, "US")
        val snapshot = NetworkSnapshot(
            carrier = networkCarrier,
            wifi = WifiStatus(connected = false),
            simCarrier = simCarrier,
        )
        assertEquals(simCarrier, snapshot.iconCarrier(useSimProvider = true))
        assertEquals(networkCarrier, snapshot.iconCarrier(useSimProvider = false))

        val airplaneSnapshot = NetworkSnapshot(
            carrier = CarrierIdentity("Airplane Mode", hasCellularService = false, isAirplaneMode = true),
            wifi = WifiStatus(connected = false),
            simCarrier = simCarrier,
        )
        assertEquals(airplaneSnapshot.carrier, airplaneSnapshot.iconCarrier(useSimProvider = true))

        val noServiceSnapshot = NetworkSnapshot(
            carrier = CarrierIdentity("No Service", hasCellularService = false, isAirplaneMode = false),
            wifi = WifiStatus(connected = false),
            simCarrier = simCarrier,
        )
        assertEquals(noServiceSnapshot.carrier, noServiceSnapshot.iconCarrier(useSimProvider = true))

        val stateStore = WidgetStateStore(context)
        stateStore.clear()
        try {
            val defaultSettings = WidgetSettings(isGrayscaleIcon = false, useSimProviderForIcon = false)
            stateStore.saveSnapshot(snapshot, defaultSettings)
            assertFalse(WidgetUpdateEngine.shouldUpdateForSnapshot(stateStore, snapshot, force = false, settings = defaultSettings))
            assertTrue(
                WidgetUpdateEngine.shouldUpdateForSnapshot(
                    stateStore,
                    snapshot,
                    force = false,
                    settings = defaultSettings.copy(isGrayscaleIcon = true),
                ),
            )
            assertTrue(
                WidgetUpdateEngine.shouldUpdateForSnapshot(
                    stateStore,
                    snapshot,
                    force = false,
                    settings = defaultSettings.copy(useSimProviderForIcon = true),
                ),
            )
        } finally {
            stateStore.clear()
            prefs.isGrayscaleIcon = false
            prefs.useSimProviderForIcon = false
        }
    }
}
