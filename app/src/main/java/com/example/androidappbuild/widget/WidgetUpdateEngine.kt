package com.example.androidappbuild.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
import com.example.androidappbuild.logo.LogoUpgradeCoordinator
import com.example.androidappbuild.logo.ProviderLogoCache
import com.example.androidappbuild.network.CarrierIdentity
import com.example.androidappbuild.network.NetworkInfoRepository
import com.example.androidappbuild.network.NetworkSnapshot
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** Serializes local widget updates. Remote artwork uses its own job and executor. */
internal class WidgetUpdateEngine(
    private val executor: Executor = Executors.newSingleThreadExecutor(),
    private val requestLogo: (Context, CarrierIdentity) -> Unit = { context, carrier ->
        LogoUpgradeCoordinator.request(context, carrier)
    },
) {
    fun enqueue(
        context: Context,
        force: Boolean,
        widgetIds: IntArray? = null,
        optionsOverride: Bundle? = null,
        onComplete: (() -> Unit)? = null,
    ) {
        val appContext = context.applicationContext ?: context
        executor.execute {
            try {
                val manager = AppWidgetManager.getInstance(appContext)
                val provider = ComponentName(appContext, CarrierWidgetProvider::class.java)
                fun matchingWidgetIds(bound: IntArray): List<Int> =
                    bound.filter { widgetIds == null || it in widgetIds }

                if (matchingWidgetIds(manager.getAppWidgetIds(provider)).isEmpty()) return@execute
                CarrierWidgetProvider.ensureNetworkMonitoring(appContext, armPendingIntents = false)
                val snapshot = NetworkInfoRepository(appContext).getNetworkSnapshotBlocking()
                val settings = WidgetPreferences(appContext).getSettings()
                val currentIds = manager.getAppWidgetIds(provider)
                val ids = matchingWidgetIds(currentIds)
                if (ids.isEmpty()) return@execute
                val publishesAllWidgets = currentIds.size == ids.size
                applySnapshot(appContext, snapshot, settings, force, publishesAllWidgets) { bitmap ->
                    for (widgetId in ids) {
                        val options = optionsOverride ?: manager.getAppWidgetOptions(widgetId)
                        manager.updateAppWidget(
                            widgetId,
                            CarrierWidgetProvider.buildRemoteViews(appContext, snapshot, bitmap, options),
                        )
                    }
                    Log.d(
                        "AndroidAppbuild",
                        "CarrierWidgetProvider: update applied carrier=${snapshot.carrier.displayName} " +
                            "hasCell=${snapshot.carrier.hasCellularService} " +
                            "airplane=${snapshot.carrier.isAirplaneMode} " +
                            "wifiConnected=${snapshot.wifi.connected}",
                    )
                }
            } finally {
                onComplete?.invoke()
            }
        }
    }

    internal fun applySnapshot(
        context: Context,
        snapshot: NetworkSnapshot,
        settings: WidgetSettings,
        force: Boolean,
        publishesAllWidgets: Boolean = true,
        publish: (Bitmap) -> Unit,
    ) {
        val store = WidgetStateStore(context)
        val cache = ProviderLogoCache(context)
        val carrier = snapshot.iconCarrier(settings.useSimProviderForIcon)
        if (shouldUpdateForSnapshot(store, snapshot, force, settings) ||
            cache.artworkRevision(cache.cacheKeyFor(carrier))?.let(store::hasArtworkChange) == true
        ) {
            val logo = cache.getImmediate(carrier, grayscale = settings.isGrayscaleIcon)
            publish(logo.bitmap)
            if (publishesAllWidgets) store.saveRenderedSnapshot(snapshot, settings, logo.artworkRevision)
        }
        requestLogo(context, carrier)
    }

    companion object {
        internal fun shouldUpdateForSnapshot(
            stateStore: WidgetStateStore,
            snapshot: NetworkSnapshot,
            force: Boolean,
            settings: WidgetSettings = WidgetSettings(),
        ): Boolean = force || stateStore.hasMeaningfulChange(snapshot, settings)
    }
}
