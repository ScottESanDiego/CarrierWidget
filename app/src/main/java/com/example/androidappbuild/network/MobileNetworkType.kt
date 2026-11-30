package com.example.androidappbuild.network

import android.content.Context
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log

@Suppress("DEPRECATION") // Retain labels for legacy technologies reported by the modem.
internal fun mobileNetworkTypeLabel(networkType: Int): String? = when (networkType) {
    TelephonyManager.NETWORK_TYPE_NR -> "5G"
    TelephonyManager.NETWORK_TYPE_LTE -> "LTE"
    TelephonyManager.NETWORK_TYPE_IWLAN -> "IWLAN"
    TelephonyManager.NETWORK_TYPE_HSPAP -> "HSPA+"
    TelephonyManager.NETWORK_TYPE_HSPA -> "HSPA"
    TelephonyManager.NETWORK_TYPE_HSUPA -> "HSUPA"
    TelephonyManager.NETWORK_TYPE_HSDPA -> "HSDPA"
    TelephonyManager.NETWORK_TYPE_UMTS -> "UMTS"
    TelephonyManager.NETWORK_TYPE_TD_SCDMA -> "TD-SCDMA"
    TelephonyManager.NETWORK_TYPE_EHRPD -> "eHRPD"
    TelephonyManager.NETWORK_TYPE_EVDO_0,
    TelephonyManager.NETWORK_TYPE_EVDO_A,
    TelephonyManager.NETWORK_TYPE_EVDO_B -> "EV-DO"
    TelephonyManager.NETWORK_TYPE_1xRTT -> "1xRTT"
    TelephonyManager.NETWORK_TYPE_CDMA -> "CDMA"
    TelephonyManager.NETWORK_TYPE_EDGE -> "EDGE"
    TelephonyManager.NETWORK_TYPE_GPRS -> "GPRS"
    TelephonyManager.NETWORK_TYPE_GSM -> "GSM"
    TelephonyManager.NETWORK_TYPE_IDEN -> "iDEN"
    else -> null
}

/** Refreshes the snapshot when the default data subscription changes radio technology. */
internal class MobileNetworkTypeObserver {
    private data class Registration(
        val subscriptionId: Int,
        val manager: TelephonyManager,
        val callback: TelephonyCallback,
    )
    @Volatile private var registration: Registration? = null

    @Synchronized
    fun register(context: Context, onChanged: () -> Unit) {
        try {
            val subId = SubscriptionManager.getDefaultDataSubscriptionId()
            if (registration?.subscriptionId == subId) return
            unregister()
            if (!SubscriptionManager.isValidSubscriptionId(subId)) return
            val base = context.getSystemService(TelephonyManager::class.java) ?: return
            val telephony = base.createForSubscriptionId(subId)
            val callback = object : TelephonyCallback(), TelephonyCallback.DataConnectionStateListener {
                private var previousType: Int? = null

                override fun onDataConnectionStateChanged(state: Int, networkType: Int) {
                    if (registration?.callback !== this) return
                    val previous = previousType
                    previousType = networkType
                    if (previous != null && previous != networkType) onChanged()
                }
            }
            registration = Registration(subId, telephony, callback)
            telephony.registerTelephonyCallback(context.mainExecutor, callback)
        } catch (e: RuntimeException) {
            unregister()
            Log.w("AndroidAppbuild", "Could not observe mobile network type", e)
        }
    }

    @Synchronized
    fun unregister() {
        val bound = registration ?: return
        registration = null
        try {
            bound.manager.unregisterTelephonyCallback(bound.callback)
        } catch (e: RuntimeException) {
            Log.w("AndroidAppbuild", "Could not unregister the mobile network type listener", e)
        }
    }
}
