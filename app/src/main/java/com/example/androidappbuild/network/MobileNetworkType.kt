package com.example.androidappbuild.network

import android.content.Context
import android.telephony.AccessNetworkConstants
import android.telephony.NetworkRegistrationInfo
import android.telephony.ServiceState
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

internal inline fun <T> readTelephony(block: () -> T): T? = try {
    block()
} catch (_: SecurityException) {
    null
} catch (_: UnsupportedOperationException) {
    null
} catch (_: IllegalArgumentException) {
    // A SIM or slot can disappear between reading the active ID and querying the manager.
    null
}

internal fun selectedDataSubscriptionId(): Int? {
    val active = readTelephony { SubscriptionManager.getActiveDataSubscriptionId() }
    if (active != null && SubscriptionManager.isValidSubscriptionId(active)) return active
    return readTelephony { SubscriptionManager.getDefaultDataSubscriptionId() }
        ?.takeIf(SubscriptionManager::isValidSubscriptionId)
}

internal data class PacketRegistration(
    val state: CellularRegistration,
    val networkType: Int? = null,
    val registeredPlmn: String? = null,
)

internal fun packetRegistration(service: ServiceState): PacketRegistration {
    val packetNetworks = service.networkRegistrationInfoList.filter {
        it.domain == NetworkRegistrationInfo.DOMAIN_PS ||
            it.domain == NetworkRegistrationInfo.DOMAIN_CS_PS
    }
    // IWLAN can be registered when the cellular radio has no packet service.
    val registered = packetNetworks.firstOrNull {
        it.isNetworkRegistered && it.transportType == AccessNetworkConstants.TRANSPORT_TYPE_WWAN
    } ?: packetNetworks.firstOrNull { it.isNetworkRegistered }
    return when {
        registered != null -> PacketRegistration(
            state = CellularRegistration.REGISTERED,
            networkType = registered.accessNetworkTechnology,
            registeredPlmn = registered.registeredPlmn,
        )
        packetNetworks.isNotEmpty() || service.state == ServiceState.STATE_POWER_OFF ->
            PacketRegistration(CellularRegistration.NOT_REGISTERED)
        else -> PacketRegistration(CellularRegistration.UNKNOWN)
    }
}

/** Observes packet service and radio technology on the active data subscription. */
internal class MobileNetworkTypeObserver {
    private data class Registration(
        val subscriptionId: Int,
        val manager: TelephonyManager,
        val callback: TelephonyCallback,
        var packet: PacketRegistration = PacketRegistration(CellularRegistration.UNKNOWN),
    )
    private var registration: Registration? = null

    @Synchronized
    fun registrationFor(subscriptionId: Int): PacketRegistration =
        registration?.takeIf { it.subscriptionId == subscriptionId }?.packet
            ?: PacketRegistration(CellularRegistration.UNKNOWN)

    @Synchronized
    fun register(context: Context, onChanged: () -> Unit) =
        register(context, selectedDataSubscriptionId(), onChanged)

    @Synchronized
    fun register(context: Context, subId: Int?, onChanged: () -> Unit) {
        try {
            if (registration?.subscriptionId == subId) return
            unregister()
            if (subId == null) return
            val base = context.getSystemService(TelephonyManager::class.java) ?: return
            val telephony = base.createForSubscriptionId(subId)
            val callback = object : TelephonyCallback(),
                TelephonyCallback.DataConnectionStateListener, TelephonyCallback.ServiceStateListener {
                private var previousDataConnection: Pair<Int, Int>? = null

                override fun onDataConnectionStateChanged(state: Int, networkType: Int) {
                    val changed = synchronized(this@MobileNetworkTypeObserver) {
                        if (registration?.callback !== this) return
                        val current = state to networkType
                        val previous = previousDataConnection
                        previousDataConnection = current
                        previous != null && previous != current
                    }
                    if (changed) onChanged()
                }

                override fun onServiceStateChanged(serviceState: ServiceState) {
                    val current = packetRegistration(serviceState)
                    synchronized(this@MobileNetworkTypeObserver) {
                        val bound = registration ?: return
                        if (bound.callback !== this || bound.packet == current) return
                        bound.packet = current
                    }
                    onChanged()
                }
            }
            registration = Registration(subId, telephony, callback)
            telephony.registerTelephonyCallback(context.mainExecutor, callback)
        } catch (e: RuntimeException) {
            unregister()
            Log.w("AndroidAppbuild", "Could not observe packet service", e)
        }
    }

    @Synchronized
    fun unregister() {
        val bound = registration ?: return
        registration = null
        try {
            bound.manager.unregisterTelephonyCallback(bound.callback)
        } catch (e: RuntimeException) {
            Log.w("AndroidAppbuild", "Could not unregister the packet service listener", e)
        }
    }
}
