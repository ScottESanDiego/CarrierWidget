package com.example.androidappbuild.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telephony.CarrierConfigManager
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import com.example.androidappbuild.R
import com.example.androidappbuild.logo.LogoFetchResult
import com.example.androidappbuild.logo.ProviderLogoCache
import com.example.androidappbuild.logo.RemoteCarrierLogoFetcher
import com.example.androidappbuild.network.CarrierDirectory
import com.example.androidappbuild.network.NetworkInfoRepository
import com.example.androidappbuild.network.NetworkSnapshot
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Home screen AppWidget showing a cached translucent carrier logo overlaid with plain-text
 * carrier name above multi-line Wi-Fi SSID, band, and channel details.
 */
class CarrierWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetNetworkMonitor.register(context)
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
        WidgetNetworkMonitor.register(context)
        updateAsync(context, appWidgetManager, appWidgetIds, force = true)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        updateAsync(
            context,
            appWidgetManager,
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
            ACTION_REFRESH,
            Intent.ACTION_LOCALE_CHANGED -> {
                updateAsync(context, manager, ids, force = true)
            }
            WidgetNetworkMonitor.ACTION_NETWORK_EVENT,
            CarrierDirectory.ACTION_UPDATED,
            CarrierConfigManager.ACTION_CARRIER_CONFIG_CHANGED,
            ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED -> {
                WidgetRefreshScheduler.scheduleDebouncedRefresh(context)
            }
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                WidgetNetworkMonitor.register(context)
                WidgetRefreshScheduler.scheduleDebouncedRefresh(context)
                WidgetRefreshScheduler.ensureMaintenanceScheduled(context)
                WidgetRefreshScheduler.ensureAirplaneModeWatch(context)
            }
        }
    }

    private fun updateAsync(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
        optionsOverride: Bundle? = null,
        force: Boolean = true,
    ) {
        val appContext = context.applicationContext ?: context
        ensureBackgroundJobsForBoundWidgets(appContext)
        val pendingResult = goAsync()
        executor.execute {
            try {
                performWidgetUpdate(
                    appContext = appContext,
                    appWidgetManager = appWidgetManager,
                    appWidgetIds = appWidgetIds,
                    optionsOverride = optionsOverride,
                    force = force,
                )
            } finally {
                pendingResult?.finish()
            }
        }
    }

    companion object {
        private const val TAG = "AndroidAppbuild"
        const val ACTION_REFRESH = "com.example.androidappbuild.ACTION_REFRESH_WIDGET"
        private const val ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED =
            "android.telephony.action.DEFAULT_DATA_SUBSCRIPTION_CHANGED"
        private const val NETWORK_ERROR_BACKOFF_MS = 5L * 60 * 1000L

        private val mainHandler = Handler(Looper.getMainLooper())
        private val executor = Executors.newSingleThreadExecutor()
        private val inFlightKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
        private val networkErrorBackoffUntilMs = ConcurrentHashMap<String, Long>()

        internal fun shouldUpdateForSnapshot(
            stateStore: WidgetStateStore,
            snapshot: NetworkSnapshot,
            force: Boolean,
            settings: WidgetSettings = WidgetSettings(),
        ): Boolean = force || stateStore.hasMeaningfulChange(snapshot, settings)

        fun refreshAllWidgets(context: Context) {
            ensureBackgroundJobsForBoundWidgets(context)
            refreshWidgets(context, force = true)
        }

        private fun ensureBackgroundJobsForBoundWidgets(context: Context) {
            val appContext = context.applicationContext ?: context
            val ensure = Runnable {
                val provider = ComponentName(appContext, CarrierWidgetProvider::class.java)
                if (AppWidgetManager.getInstance(appContext).getAppWidgetIds(provider).isNotEmpty()) {
                    WidgetRefreshScheduler.ensureMaintenanceScheduled(appContext)
                    WidgetRefreshScheduler.ensureAirplaneModeWatch(appContext)
                }
            }
            // Check on the same thread that handles cancellation when the last widget is removed.
            if (Looper.myLooper() == mainHandler.looper) {
                ensure.run()
            } else {
                mainHandler.post(ensure)
            }
        }

        fun refreshWidgets(
            context: Context,
            force: Boolean = true,
            onComplete: (() -> Unit)? = null,
        ) {
            val appContext = context.applicationContext ?: context
            val manager = AppWidgetManager.getInstance(appContext)
            executor.execute {
                try {
                    val ids = manager.getAppWidgetIds(ComponentName(appContext, CarrierWidgetProvider::class.java))
                    if (ids.isEmpty()) return@execute
                    performWidgetUpdate(
                        appContext = appContext,
                        appWidgetManager = manager,
                        appWidgetIds = ids,
                        force = force,
                    )
                } finally {
                    onComplete?.invoke()
                }
            }
        }

        private fun performWidgetUpdate(
            appContext: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetIds: IntArray,
            optionsOverride: Bundle? = null,
            force: Boolean = true,
        ) {
            WidgetNetworkMonitor.register(appContext, armPendingIntents = false)
            val snapshot = NetworkInfoRepository(appContext).getNetworkSnapshotBlocking()
            val settings = WidgetPreferences(appContext).getSettings()
            val stateStore = WidgetStateStore(appContext)
            if (!shouldUpdateForSnapshot(stateStore, snapshot, force, settings)) {
                Log.d(
                    TAG,
                    "CarrierWidgetProvider: update skipped (unchanged) carrier=${snapshot.carrier.displayName}",
                )
                return
            }
            val logoCache = ProviderLogoCache(appContext)
            val logoCarrier = snapshot.iconCarrier(settings.useSimProviderForIcon)

            // Step 1: Instant offline-first render from memory/disk cache or procedural fallback.
            val immediate = logoCache.getImmediate(logoCarrier, grayscale = settings.isGrayscaleIcon)
            updateWidgetInstances(
                appContext = appContext,
                appWidgetManager = appWidgetManager,
                appWidgetIds = appWidgetIds,
                snapshot = snapshot,
                logoBitmap = immediate.bitmap,
                optionsOverride = optionsOverride,
            )
            stateStore.saveSnapshot(snapshot, settings)
            Log.d(
                TAG,
                "CarrierWidgetProvider: update applied carrier=${snapshot.carrier.displayName} " +
                    "logoCarrier=${logoCarrier.displayName} " +
                    "grayscale=${settings.isGrayscaleIcon} " +
                    "useSimIcon=${settings.useSimProviderForIcon} " +
                    "hasCell=${snapshot.carrier.hasCellularService} " +
                    "airplane=${snapshot.carrier.isAirplaneMode} " +
                    "wifiConnected=${snapshot.wifi.connected} ssid=${snapshot.wifi.ssid}",
            )

            // Step 2: Hybrid background upgrade from Wikidata / iTunes / Wikimedia Commons with dedup & backoff.
            if (logoCarrier.isAirplaneMode || !logoCarrier.hasCellularService) {
                return
            }
            val cacheKey = immediate.cacheKey
            val now = System.currentTimeMillis()
            val backoffUntil = networkErrorBackoffUntilMs[cacheKey]
            val suppressedByBackoff = backoffUntil != null && now < backoffUntil
            if (!immediate.needsRemoteRefresh || suppressedByBackoff || !inFlightKeys.add(cacheKey)) {
                return
            }

            try {
                when (val result = RemoteCarrierLogoFetcher().fetchLogo(logoCarrier)) {
                    is LogoFetchResult.Success -> {
                        networkErrorBackoffUntilMs.remove(cacheKey)
                        Log.d(
                            TAG,
                            "CarrierWidgetProvider: remote logo fetched for ${logoCarrier.displayName} url=${result.sourceUrl}",
                        )
                        val upgraded = logoCache.storeRemoteLogo(
                            carrier = logoCarrier,
                            rawBitmap = result.bitmap,
                            sourceUrl = result.sourceUrl,
                            grayscale = settings.isGrayscaleIcon,
                        )
                        updateWidgetInstances(
                            appContext = appContext,
                            appWidgetManager = appWidgetManager,
                            appWidgetIds = appWidgetIds,
                            snapshot = snapshot,
                            logoBitmap = upgraded.bitmap,
                            optionsOverride = optionsOverride,
                        )
                    }
                    LogoFetchResult.NotFound -> {
                        networkErrorBackoffUntilMs.remove(cacheKey)
                        Log.d(
                            TAG,
                            "CarrierWidgetProvider: remote logo not found for ${logoCarrier.displayName}",
                        )
                        logoCache.markRemoteNotFound(logoCarrier)
                    }
                    is LogoFetchResult.NetworkError -> {
                        Log.w(
                            TAG,
                            "CarrierWidgetProvider: remote logo network error for ${logoCarrier.displayName}: ${result.message}",
                        )
                        networkErrorBackoffUntilMs[cacheKey] = System.currentTimeMillis() + NETWORK_ERROR_BACKOFF_MS
                    }
                }
            } finally {
                inFlightKeys.remove(cacheKey)
            }
        }

        private fun updateWidgetInstances(
            appContext: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetIds: IntArray,
            snapshot: NetworkSnapshot,
            logoBitmap: Bitmap,
            optionsOverride: Bundle?,
        ) {
            for (widgetId in appWidgetIds) {
                val opts = optionsOverride ?: appWidgetManager.getAppWidgetOptions(widgetId)
                appWidgetManager.updateAppWidget(
                    widgetId,
                    buildRemoteViews(appContext, snapshot, logoBitmap, opts),
                )
            }
        }

        fun buildRemoteViews(
            context: Context,
            snapshot: NetworkSnapshot,
            logoBitmap: Bitmap,
            options: Bundle? = null,
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_carrier_status)
            views.setImageViewBitmap(R.id.widget_logo, logoBitmap)
            val showCarrier = snapshot.carrier.hasCellularService && !snapshot.carrier.isAirplaneMode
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

            val wifiText = snapshot.wifi.formatOverlayText(compact = isCompact)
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

            val refreshIntent = Intent(context, CarrierWidgetProvider::class.java).apply {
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
