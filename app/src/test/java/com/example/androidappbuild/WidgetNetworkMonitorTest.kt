package com.example.androidappbuild

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.androidappbuild.widget.CarrierWidgetProvider
import com.example.androidappbuild.widget.WidgetNetworkMonitor
import com.example.androidappbuild.widget.WidgetRefreshReceiver
import com.example.androidappbuild.widget.WidgetTelephonyReceiver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowConnectivityManager
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowSubscriptionManager
import org.robolectric.util.ReflectionHelpers

@RunWith(AndroidJUnit4::class)
@Config(sdk = [37])
class WidgetNetworkMonitorTest {
    private lateinit var context: Context
    private lateinit var manager: ConnectivityManager
    private lateinit var shadow: ShadowConnectivityManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WidgetNetworkMonitor.unregister(context)
        manager = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
        shadow = shadowOf(manager)
    }

    @After
    fun tearDown() {
        WidgetNetworkMonitor.unregister(context)
    }

    @Test
    @Suppress("DEPRECATION") // Configure the shadow's default Wi-Fi and a non-default cellular network.
    fun `fallback waits for the last matching network and uses a fresh identity after recovery`() {
        shadow.setActiveNetworkInfo(checkNotNull(manager.getNetworkInfo(ConnectivityManager.TYPE_WIFI)))
        val wifi = checkNotNull(manager.activeNetwork)
        val cell = manager.allNetworks.single { it != wifi }
        shadow.setNetworkCapabilities(wifi, internetCapabilities(NetworkCapabilities.TRANSPORT_WIFI))
        shadow.setNetworkCapabilities(cell, internetCapabilities(NetworkCapabilities.TRANSPORT_CELLULAR))

        WidgetNetworkMonitor.register(context)
        assertTrue(shadow.networkCallbackPendingIntents.isEmpty())

        val callback = shadow.networkCallbacks.single {
            it.javaClass.simpleName == "TransportCallback" &&
                ReflectionHelpers.getField<Int>(it, "transport") == NetworkCapabilities.TRANSPORT_CELLULAR
        }
        val otherCell = ShadowNetwork.newInstance(50)
        callback.onAvailable(otherCell)
        callback.onLost(cell)
        assertTrue(shadow.networkCallbackPendingIntents.isEmpty())

        callback.onLost(otherCell)
        val first = shadow.networkCallbackPendingIntents.single()
        val firstIntent = shadowOf(first).savedIntent
        assertEquals(ComponentName(context, WidgetRefreshReceiver::class.java), firstIntent.component)
        callback.onAvailable(cell)
        assertTrue(shadow.networkCallbackPendingIntents.isEmpty())
        callback.onLost(cell)
        val rearmedIntent = shadowOf(shadow.networkCallbackPendingIntents.single()).savedIntent
        assertNotEquals(firstIntent.identifier, rearmedIntent.identifier)
    }

    @Test
    fun `inactive Wi-Fi and cellular fallbacks have distinct intent filters`() {
        shadow.clearAllNetworks()
        WidgetNetworkMonitor.register(context)

        val intents = shadow.networkCallbackPendingIntents.map { shadowOf(it).savedIntent }
        assertEquals(2, intents.size)
        assertFalse(intents[0].filterEquals(intents[1]))
    }

    @Test
    @Suppress("DEPRECATION") // The shadow supplies a Wi-Fi and cellular network by default.
    fun `preview shares default-route events and survives widget monitor shutdown`() {
        shadow.setActiveNetworkInfo(checkNotNull(manager.getNetworkInfo(ConnectivityManager.TYPE_WIFI)))
        val wifi = checkNotNull(manager.activeNetwork)
        val cell = manager.allNetworks.single { it != wifi }
        val cellCapabilities = internetCapabilities(NetworkCapabilities.TRANSPORT_CELLULAR)
        shadow.setNetworkCapabilities(wifi, internetCapabilities(NetworkCapabilities.TRANSPORT_WIFI))
        shadow.setNetworkCapabilities(cell, cellCapabilities)

        var notifications = 0
        val listener: () -> Unit = { notifications++ }
        WidgetNetworkMonitor.addPreviewListener(context, listener)
        try {
            val callback = ReflectionHelpers.getField<ConnectivityManager.NetworkCallback>(
                WidgetNetworkMonitor, "defaultNetworkCallback",
            )
            WidgetNetworkMonitor.register(context)
            WidgetNetworkMonitor.unregister(context)
            assertTrue(shadow.networkCallbackPendingIntents.isEmpty())

            // Both transports are already up. Only the system default changes.
            callback.onCapabilitiesChanged(cell, cellCapabilities)
            assertEquals(1, notifications)
            callback.onLost(wifi)
            callback.onCapabilitiesChanged(cell, cellCapabilities)
            assertEquals(1, notifications)
        } finally {
            WidgetNetworkMonitor.removePreviewListener(context, listener)
        }
    }

    @Test
    fun `visible preview rechecks active SIM and handles system telephony events without widgets`() {
        ShadowSubscriptionManager.setDefaultDataSubscriptionId(11)
        ShadowSubscriptionManager.setActiveDataSubscriptionId(11)
        var notifications = 0
        val listener: () -> Unit = { notifications++ }
        WidgetNetworkMonitor.addPreviewListener(context, listener)
        try {
            ShadowSubscriptionManager.setActiveDataSubscriptionId(12)
            WidgetNetworkMonitor.checkPreviewSubscription(context)
            WidgetNetworkMonitor.checkPreviewSubscription(context)
            assertEquals(1, notifications)

            val systemIntent = Intent("android.intent.action.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED")
            WidgetTelephonyReceiver().onReceive(context, systemIntent)
            assertEquals(2, notifications)
            assertTrue(shadow.networkCallbackPendingIntents.isEmpty())
        } finally {
            WidgetNetworkMonitor.removePreviewListener(context, listener)
        }
    }

    @Test
    fun `widget and private message receivers are not exported`() {
        fun exported(type: Class<*>): Boolean = context.packageManager.getReceiverInfo(
            ComponentName(context, type),
            PackageManager.ComponentInfoFlags.of(0),
        ).exported

        assertFalse(exported(CarrierWidgetProvider::class.java))
        assertFalse(exported(WidgetRefreshReceiver::class.java))
        assertTrue(exported(WidgetTelephonyReceiver::class.java))
    }

    private fun internetCapabilities(transport: Int): NetworkCapabilities {
        val request = NetworkRequest.Builder()
            .addTransportType(transport)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val capabilities = ShadowNetworkCapabilities.newInstance()
        val shadow = shadowOf(capabilities)
        shadow.addTransportType(transport)
        request.capabilities.forEach { shadow.addCapability(it) }
        assertTrue("The fixture must satisfy the transport request", request.canBeSatisfiedBy(capabilities))
        return capabilities
    }
}
