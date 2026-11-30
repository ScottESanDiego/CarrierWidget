package com.example.androidappbuild.widget

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.telephony.CarrierConfigManager
import com.example.androidappbuild.network.CarrierDirectory

/** Receives in-app messages and the app's explicit PendingIntents. */
internal class WidgetRefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            CarrierWidgetProvider.ACTION_REFRESH ->
                CarrierWidgetProvider.refreshWidgetsFromBroadcast(context, goAsync())
            WidgetNetworkMonitor.ACTION_NETWORK_EVENT,
            CarrierDirectory.ACTION_UPDATED -> scheduleIfWidgetsBound(context)
        }
    }
}

/** Allows delivery by the privileged telephony process only for protected system actions. */
internal class WidgetTelephonyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            CarrierConfigManager.ACTION_CARRIER_CONFIG_CHANGED,
            ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED -> {
                WidgetNetworkMonitor.onTelephonyChanged(context)
                scheduleIfWidgetsBound(context)
            }
        }
    }

    companion object {
        private const val ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED =
            "android.intent.action.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED"
    }
}

private fun scheduleIfWidgetsBound(context: Context) {
    val provider = ComponentName(context, CarrierWidgetProvider::class.java)
    if (AppWidgetManager.getInstance(context).getAppWidgetIds(provider).isNotEmpty()) {
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)
    }
}
