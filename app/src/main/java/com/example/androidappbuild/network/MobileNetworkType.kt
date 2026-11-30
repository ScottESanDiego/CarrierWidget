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
    private var manager: TelephonyManager? = null
    @Volatile private var listener: TelephonyCallback? = null

    fun register(context: Context, onChanged: () -> Unit) {
        try {
            val subId = SubscriptionManager.getDefaultDataSubscriptionId()
            if (manager?.subscriptionId == subId && listener != null) return
            unregister()
            if (!SubscriptionManager.isValidSubscriptionId(subId)) return
            val base = context.getSystemService(TelephonyManager::class.java) ?: return
            val telephony = base.createForSubscriptionId(subId)
            val callback = object : TelephonyCallback(), TelephonyCallback.DataConnectionStateListener {
                private var previousType: Int? = null

                override fun onDataConnectionStateChanged(state: Int, networkType: Int) {
                    if (listener !== this) return
                    val previous = previousType
                    previousType = networkType
                    if (previous != null && previous != networkType) onChanged()
                }
            }
            listener = callback
            telephony.registerTelephonyCallback(context.mainExecutor, callback)
            manager = telephony
        } catch (e: RuntimeException) {
            listener = null
            Log.w("AndroidAppbuild", "Could not observe mobile network type", e)
        }
    }

    fun unregister() {
        val callback = listener
        val telephony = manager
        listener = null
        manager = null
        if (callback == null || telephony == null) return
        try {
            telephony.unregisterTelephonyCallback(callback)
        } catch (e: RuntimeException) {
            Log.w("AndroidAppbuild", "Could not unregister the mobile network type listener", e)
        }
    }
}
