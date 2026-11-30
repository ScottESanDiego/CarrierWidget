package com.example.androidappbuild

import android.content.Context
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.androidappbuild.network.MobileNetworkTypeObserver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSubscriptionManager

@RunWith(AndroidJUnit4::class)
@Config(sdk = [37])
class MobileNetworkTypeObserverTest {
    @Test
    fun `notifies changes once and ignores callbacks from replaced subscriptions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = checkNotNull(context.getSystemService(TelephonyManager::class.java))
        val shadow = shadowOf(manager)
        shadow.setTelephonyManagerForSubscriptionId(11, manager)
        shadow.setTelephonyManagerForSubscriptionId(12, manager)
        val observer = MobileNetworkTypeObserver()
        var changes = 0
        val onChanged: () -> Unit = { changes++ }

        ShadowSubscriptionManager.setDefaultDataSubscriptionId(11)
        observer.register(context, onChanged)
        val first = shadow.lastTelephonyCallback as TelephonyCallback.DataConnectionStateListener
        observer.register(context, onChanged)
        assertSame(first, shadow.lastTelephonyCallback)
        first.onDataConnectionStateChanged(TelephonyManager.DATA_CONNECTED, TelephonyManager.NETWORK_TYPE_LTE)
        first.onDataConnectionStateChanged(TelephonyManager.DATA_CONNECTED, TelephonyManager.NETWORK_TYPE_LTE)
        first.onDataConnectionStateChanged(TelephonyManager.DATA_CONNECTED, TelephonyManager.NETWORK_TYPE_NR)
        assertEquals(1, changes)

        ShadowSubscriptionManager.setDefaultDataSubscriptionId(12)
        observer.register(context, onChanged)
        val second = shadow.lastTelephonyCallback as TelephonyCallback.DataConnectionStateListener
        assertNotSame(first, second)
        first.onDataConnectionStateChanged(TelephonyManager.DATA_CONNECTED, TelephonyManager.NETWORK_TYPE_LTE)
        second.onDataConnectionStateChanged(TelephonyManager.DATA_CONNECTED, TelephonyManager.NETWORK_TYPE_NR)
        second.onDataConnectionStateChanged(TelephonyManager.DATA_CONNECTED, TelephonyManager.NETWORK_TYPE_IWLAN)
        assertEquals(2, changes)

        observer.unregister()
        second.onDataConnectionStateChanged(TelephonyManager.DATA_CONNECTED, TelephonyManager.NETWORK_TYPE_NR)
        assertEquals(2, changes)
    }
}
