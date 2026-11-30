package com.example.androidappbuild.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import com.example.androidappbuild.R
import com.example.androidappbuild.network.NetworkSnapshot

/**
 * Home screen AppWidget showing a cached translucent carrier logo overlaid with plain-text
 * carrier name above multi-line Wi-Fi SSID, band, and channel details.
 */
class CarrierWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        ensureNetworkMonitoring(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetNetworkMonitor.unregister(context)
        WidgetRefreshScheduler.cancelPendingRefresh(context)
        WidgetRefreshScheduler.cancelMaintenance(context)
        WidgetRefreshScheduler.cancelAirplaneModeWatch(context)
        WidgetStateStore(context).clear()
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        if (appWidgetIds.isEmpty()) return
        ensureNetworkMonitoring(context)
        updateAsync(context, appWidgetIds, force = true)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        updateAsync(
            context,
            intArrayOf(appWidgetId),
            optionsOverride = newOptions,
            force = true,
        )
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, CarrierWidgetProvider::class.java))
        if (ids.isEmpty()) return

        when (action) {
            // Upgrades can leave the old app-owned tap PendingIntent on an existing widget.
            ACTION_REFRESH,
            Intent.ACTION_LOCALE_CHANGED -> updateAsync(context, ids, force = true)
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                ensureNetworkMonitoring(context)
                WidgetRefreshScheduler.scheduleDebouncedRefresh(context)
                WidgetRefreshScheduler.ensureMaintenanceScheduled(context)
                WidgetRefreshScheduler.ensureAirplaneModeWatch(context)
            }
        }
    }

    private fun updateAsync(
        context: Context,
        appWidgetIds: IntArray,
        optionsOverride: Bundle? = null,
        force: Boolean,
    ) {
        ensureBackgroundJobsForBoundWidgets(context)
        val pendingResult = goAsync()
        updateEngine.enqueue(
            context,
            force,
            appWidgetIds,
            optionsOverride,
            onComplete = { pendingResult?.finish() },
        )
    }

    companion object {
        const val ACTION_REFRESH = "com.example.androidappbuild.ACTION_REFRESH_WIDGET"

        private val mainHandler = Handler(Looper.getMainLooper())
        private val updateEngine = WidgetUpdateEngine()

        fun refreshAllWidgets(context: Context) {
            ensureBackgroundJobsForBoundWidgets(context)
            refreshWidgets(context, force = true)
        }

        internal fun refreshWidgetsFromBroadcast(
            context: Context,
            pendingResult: BroadcastReceiver.PendingResult?,
        ) {
            ensureBackgroundJobsForBoundWidgets(context)
            updateEngine.enqueue(context, force = true, onComplete = { pendingResult?.finish() })
        }

        private fun ensureBackgroundJobsForBoundWidgets(context: Context) {
            forBoundWidgets(context) { appContext ->
                WidgetRefreshScheduler.ensureMaintenanceScheduled(appContext)
                WidgetRefreshScheduler.ensureAirplaneModeWatch(appContext)
            }
        }

        internal fun ensureNetworkMonitoring(context: Context, armPendingIntents: Boolean = true) {
            forBoundWidgets(context) { appContext ->
                WidgetNetworkMonitor.register(appContext, armPendingIntents)
            }
        }

        private fun forBoundWidgets(context: Context, action: (Context) -> Unit) {
            val appContext = context.applicationContext ?: context
            val ensure = Runnable {
                val provider = ComponentName(appContext, CarrierWidgetProvider::class.java)
                if (AppWidgetManager.getInstance(appContext).getAppWidgetIds(provider).isNotEmpty()) {
                    action(appContext)
                }
            }
            // Check on the same thread that handles cancellation when the last widget is removed.
            if (Looper.myLooper() == mainHandler.looper) {
                ensure.run()
            } else {
                mainHandler.post(ensure)
            }
        }

        internal fun refreshWidgets(
            context: Context,
            force: Boolean = true,
            onComplete: (() -> Unit)? = null,
        ) {
            updateEngine.enqueue(context, force, onComplete = onComplete)
        }

        fun buildRemoteViews(
            context: Context,
            snapshot: NetworkSnapshot,
            logoBitmap: Bitmap,
            options: Bundle? = null,
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_carrier_status)
            views.setImageViewBitmap(R.id.widget_logo, logoBitmap)
            val showCarrier = snapshot.carrier.hasCarrierName
            if (showCarrier) {
                views.setViewVisibility(R.id.widget_carrier_name, View.VISIBLE)
                views.setTextViewText(R.id.widget_carrier_name, snapshot.carrier.displayName)
            } else {
                views.setViewVisibility(R.id.widget_carrier_name, View.GONE)
            }

            val minW = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) ?: 0
            val minH = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) ?: 0
            val isCompact = (minW in 1..89) || (minH in 1..89)
            val (carrierTextSizeSp, detailTextSizeSp) =
                widgetOverlayTextSizes(isCompact, snapshot.wifi.displayMloLinks.size)
            views.setTextViewTextSize(
                R.id.widget_carrier_name,
                TypedValue.COMPLEX_UNIT_SP,
                carrierTextSizeSp,
            )
            views.setTextViewTextSize(
                R.id.widget_wifi_info,
                TypedValue.COMPLEX_UNIT_SP,
                detailTextSizeSp,
            )
            val mobileNetworkType = snapshot.carrier.mobileNetworkType
            if (showCarrier && mobileNetworkType != null) {
                views.setTextViewText(R.id.widget_mobile_network_type, mobileNetworkType)
                views.setTextViewTextSize(R.id.widget_mobile_network_type, TypedValue.COMPLEX_UNIT_SP, detailTextSizeSp)
                views.setViewVisibility(R.id.widget_mobile_network_type, View.VISIBLE)
            } else {
                views.setViewVisibility(R.id.widget_mobile_network_type, View.GONE)
            }

            val wifiText = snapshot.wifi.formatOverlayText(context, compact = isCompact)
            if (wifiText != null) {
                val ssid = snapshot.wifi.ssid
                val wifiOverlay = if (ssid.isNullOrEmpty()) {
                    wifiText
                } else {
                    val metrics = context.resources.displayMetrics
                    val carrierPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, carrierTextSizeSp, metrics)
                    val wifiPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, detailTextSizeSp, metrics)
                    SpannableString(wifiText).apply {
                        setSpan(StyleSpan(Typeface.BOLD), 0, ssid.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        setSpan(
                            RelativeSizeSpan(carrierPx / wifiPx),
                            0,
                            ssid.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                    }
                }
                views.setViewVisibility(R.id.widget_wifi_info, View.VISIBLE)
                views.setTextViewText(R.id.widget_wifi_info, wifiOverlay)
            } else {
                views.setViewVisibility(R.id.widget_wifi_info, View.GONE)
            }

            val refreshIntent = Intent(context, WidgetRefreshReceiver::class.java).apply {
                action = ACTION_REFRESH
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                0,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_root, pendingIntent)
            return views
        }
    }
}
