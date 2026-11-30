package com.example.androidappbuild.logo

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.app.job.JobWorkItem
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Network
import android.os.PersistableBundle
import android.os.SystemClock
import android.util.Log
import com.example.androidappbuild.network.CarrierIdentity
import com.example.androidappbuild.widget.CarrierWidgetProvider
import java.io.IOException

/** Shares scheduled logo downloads between the widget and its preview. */
internal object LogoUpgradeCoordinator {
    const val ACTION_COMPLETED = "com.example.androidappbuild.LOGO_UPGRADE_COMPLETED"
    const val EXTRA_CACHE_KEY = "cacheKey"
    internal const val JOB_ID = 4205
    private const val TAG = "AndroidAppbuild"
    private const val MAX_DELIVERIES = 3
    private const val NAME = "displayName"
    private const val MCC = "mcc"
    private const val COUNTRY = "countryIso"
    private val requests = LogoRequests()

    /** Returns true when an upgrade is pending, including work a caller already queued. */
    fun request(context: Context, carrier: CarrierIdentity, logo: CachedLogoResult): Boolean =
        logo.needsRemoteRefresh && enqueue(context, carrier, logo.cacheKey)

    fun request(context: Context, carrier: CarrierIdentity): Boolean {
        if (!carrier.hasCarrierName) return false
        val cache = ProviderLogoCache(context)
        val key = cache.cacheKeyFor(carrier)
        return cache.needsRemoteRefresh(key) && enqueue(context, carrier, key)
    }

    private fun enqueue(context: Context, carrier: CarrierIdentity, key: String): Boolean {
        if (!carrier.hasCarrierName) return false
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
        val generation = ProviderLogoCache(context).cacheGeneration()
        return requests.enqueue(key, generation) {
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, LogoUpgradeJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .build()
            val extras = PersistableBundle().apply {
                putString(EXTRA_CACHE_KEY, key)
                putString(NAME, carrier.displayName)
                putString(MCC, carrier.mcc)
                putString(COUNTRY, carrier.countryIso)
            }
            try {
                val work = JobWorkItem.Builder().setExtras(extras).build()
                scheduler.enqueue(job, work) == JobScheduler.RESULT_SUCCESS
            } catch (e: RuntimeException) {
                Log.w(TAG, "Could not enqueue carrier artwork upgrade", e)
                false
            }
        }
    }

    fun process(context: Context, work: JobWorkItem, network: Network?, isStopped: () -> Boolean) {
        val key = work.extras.getString(EXTRA_CACHE_KEY) ?: return
        val name = work.extras.getString(NAME).orEmpty()
        val carrier = CarrierIdentity(
            displayName = name,
            mcc = work.extras.getString(MCC),
            countryIso = work.extras.getString(COUNTRY),
            hasCellularService = true,
        )
        val cache = ProviderLogoCache(context)
        val generation = cache.cacheGeneration()
        var networkError: Boolean? = null
        var changed = false
        try {
            if (name.isBlank() || cache.cacheKeyFor(carrier) != key) return
            if (requests.isBackingOff(key, generation) || !cache.needsRemoteRefresh(key)) return
            if (network == null || work.deliveryCount > MAX_DELIVERIES) {
                networkError = true
                return
            }
            networkError = false
            when (val result = RemoteCarrierLogoFetcher(UrlConnectionHttpFetcher(network::openConnection)).fetchLogo(carrier)) {
                is LogoFetchResult.Success -> {
                    try {
                        if (!isStopped()) {
                            changed = cache.applyIfCurrent(generation) {
                                cache.storeRemoteLogo(carrier, result.bitmap, result.sourceUrl)
                            }
                        }
                    } finally {
                        result.bitmap.recycle()
                    }
                }
                LogoFetchResult.NotFound -> {
                    if (!isStopped()) {
                        cache.applyIfCurrent(generation) { cache.markRemoteNotFound(carrier) }
                    }
                }
                is LogoFetchResult.NetworkError -> networkError = true
            }
        } catch (e: IOException) {
            networkError = true
            Log.w(TAG, "Could not persist carrier artwork or lookup result", e)
        } catch (e: RuntimeException) {
            networkError = true
            Log.w(TAG, "Carrier artwork upgrade failed", e)
        } finally {
            // Stop leaves the work in JobScheduler's queue for redelivery on a suitable network.
            if (!isStopped()) {
                requests.finish(key, generation, networkError)
                if (changed || cache.cacheGeneration() != generation) {
                    CarrierWidgetProvider.refreshWidgets(context, force = false)
                }
                context.sendBroadcast(
                    Intent(ACTION_COMPLETED).setPackage(context.packageName).putExtra(EXTRA_CACHE_KEY, key),
                )
            }
        }
    }
}

/** Bounds pending keys and expires transient failure records across both callers. */
internal class LogoRequests(private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime) {
    private data class Retry(val generation: Long, val afterMs: Long)

    private val pending = mutableSetOf<String>()
    private val retries = linkedMapOf<String, Retry>()

    @Synchronized
    fun enqueue(key: String, generation: Long, schedule: () -> Boolean): Boolean {
        if (pending.contains(key)) return true
        if (isBackingOff(key, generation) || pending.size >= MAX_PENDING) return false
        if (!schedule()) return false
        pending.add(key)
        return true
    }

    @Synchronized
    fun isBackingOff(key: String, generation: Long): Boolean {
        val now = elapsedRealtime()
        retries.values.removeAll { it.afterMs <= now || it.generation != generation }
        return key in retries
    }

    @Synchronized
    fun finish(key: String, generation: Long, networkError: Boolean?) {
        pending.remove(key)
        if (networkError == null) return
        retries.remove(key)
        if (!networkError) return
        isBackingOff(key, generation)
        if (retries.size >= MAX_RETRIES) retries.remove(retries.keys.first())
        retries[key] = Retry(generation, elapsedRealtime() + BACKOFF_MS)
    }

    companion object {
        private const val MAX_PENDING = 8
        private const val MAX_RETRIES = 50
        internal const val BACKOFF_MS = 5L * 60 * 1000
    }
}
