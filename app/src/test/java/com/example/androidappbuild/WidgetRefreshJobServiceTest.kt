package com.example.androidappbuild

import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobWorkItem
import android.appwidget.AppWidgetManager
import android.content.ClipData
import android.content.Context
import android.net.Network
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.PersistableBundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.androidappbuild.logo.LogoUpgradeCoordinator
import com.example.androidappbuild.logo.LogoUpgradeJobService
import com.example.androidappbuild.logo.ProviderLogoCache
import com.example.androidappbuild.network.CarrierIdentity
import com.example.androidappbuild.widget.CarrierWidgetProvider
import com.example.androidappbuild.widget.WidgetRefreshJobService
import com.example.androidappbuild.widget.WidgetRefreshScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.util.ReflectionHelpers
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@Config(sdk = [37])
class WidgetRefreshJobServiceTest {
    @Test
    fun `a job delivered without widgets cancels maintenance and the airplane watch`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scheduler = context.getSystemService(JobScheduler::class.java)!!
        val controller = Robolectric.buildService(WidgetRefreshJobService::class.java).create()
        try {
            assertTrue(WidgetRefreshScheduler.ensureMaintenanceScheduled(context))
            WidgetRefreshScheduler.ensureAirplaneModeWatch(context)
            assertFalse(controller.get().onStartJob(params(WidgetRefreshScheduler.MAINTENANCE_JOB_ID)))
            assertNull(scheduler.getPendingJob(WidgetRefreshScheduler.MAINTENANCE_JOB_ID))
            assertNull(scheduler.getPendingJob(WidgetRefreshScheduler.AIRPLANE_MODE_JOB_ID))
        } finally {
            controller.destroy()
        }
    }

    @Test
    @Config(shadows = [BlockingArtworkJobParameters::class])
    fun `artwork job stop matches parcelled parameters by ID and interrupts the active worker`() {
        BlockingArtworkJobParameters.dequeued = CountDownLatch(1)
        BlockingArtworkJobParameters.interrupted = CountDownLatch(1)
        BlockingArtworkJobParameters.shouldBlock = true
        val controller = Robolectric.buildService(LogoUpgradeJobService::class.java).create()
        try {
            val service = controller.get()
            val jobId = LogoUpgradeCoordinator.JOB_ID
            assertTrue(service.onStartJob(params(jobId)))
            assertTrue(BlockingArtworkJobParameters.dequeued.await(5, TimeUnit.SECONDS))

            // A stop arrives in a separate Binder transaction with newly constructed parameters.
            assertTrue(service.onStopJob(params(jobId)))
            assertTrue(BlockingArtworkJobParameters.interrupted.await(5, TimeUnit.SECONDS))
            assertFalse(service.onStopJob(params(jobId + 1)))
        } finally {
            controller.destroy()
        }
    }

    @Test
    @Config(shadows = [BlockingArtworkJobParameters::class])
    fun `artwork job asks for retry when dequeue returns null before a scheduler stop arrives`() {
        BlockingArtworkJobParameters.dequeued = CountDownLatch(1)
        BlockingArtworkJobParameters.shouldBlock = false
        val controller = Robolectric.buildService(LogoUpgradeJobService::class.java).create()
        try {
            val service = controller.get()
            val jobId = LogoUpgradeCoordinator.JOB_ID
            assertTrue(service.onStartJob(params(jobId)))
            val run = ReflectionHelpers.getField<Any>(service, "running")
            val task = ReflectionHelpers.getField<Future<*>>(run, "future")
            task.get(5, TimeUnit.SECONDS)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertTrue(service.onStopJob(params(jobId)))
        } finally {
            controller.destroy()
        }
    }

    @Test
    @Config(shadows = [HandoffArtworkJobParameters::class, RecordingArtworkNetwork::class])
    fun `artwork job uses the newly assigned network for the next work item`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cache = ProviderLogoCache(context)
        fun artworkWork(name: String): JobWorkItem = JobWorkItem.Builder()
            .setExtras(PersistableBundle().apply {
                putString(LogoUpgradeCoordinator.EXTRA_CACHE_KEY, cache.cacheKeyFor(CarrierIdentity(name)))
                putString("displayName", name)
            })
            .build()

        val firstNetwork = ShadowNetwork.newInstance(10)
        val nextNetwork = ShadowNetwork.newInstance(20)
        HandoffArtworkJobParameters.first = artworkWork("First Route Carrier")
        HandoffArtworkJobParameters.second = artworkWork("Next Route Carrier")
        HandoffArtworkJobParameters.atHandoff = CountDownLatch(1)
        HandoffArtworkJobParameters.continueWork = CountDownLatch(1)
        HandoffArtworkJobParameters.dequeues = 0
        RecordingArtworkNetwork.requests.clear()

        val controller = Robolectric.buildService(LogoUpgradeJobService::class.java).create()
        try {
            val service = controller.get()
            val jobId = LogoUpgradeCoordinator.JOB_ID
            assertTrue(service.onStartJob(params(jobId, firstNetwork)))
            assertTrue(HandoffArtworkJobParameters.atHandoff.await(5, TimeUnit.SECONDS))
            service.onNetworkChanged(params(jobId, nextNetwork))
            HandoffArtworkJobParameters.continueWork.countDown()
            val run = ReflectionHelpers.getField<Any>(service, "running")
            ReflectionHelpers.getField<Future<*>>(run, "future").get(5, TimeUnit.SECONDS)

            assertEquals(listOf(firstNetwork, nextNetwork), RecordingArtworkNetwork.requests.distinct())
            assertEquals(nextNetwork, RecordingArtworkNetwork.requests.last())
        } finally {
            HandoffArtworkJobParameters.continueWork.countDown()
            controller.destroy()
        }
    }

    @Test
    fun `stopping maintenance requests retry only when its successor is missing`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scheduler = context.getSystemService(JobScheduler::class.java)!!
        val widgetManager = Shadows.shadowOf(AppWidgetManager.getInstance(context))
        widgetManager.createWidget(CarrierWidgetProvider::class.java, R.layout.widget_carrier_status)
        val controller = Robolectric.buildService(WidgetRefreshJobService::class.java).create()
        val jobId = WidgetRefreshScheduler.MAINTENANCE_JOB_ID
        val successorId = WidgetRefreshScheduler.MAINTENANCE_ALTERNATE_JOB_ID
        try {
            val service = controller.get()
            assertTrue(service.onStartJob(params(jobId)))
            assertNotNull(scheduler.getPendingJob(successorId))
            assertFalse(service.onStopJob(params(jobId)))

            assertTrue(service.onStartJob(params(jobId)))
            scheduler.cancel(successorId)
            assertTrue(service.onStopJob(params(jobId)))
        } finally {
            controller.destroy()
            CarrierWidgetProvider().onDisabled(context)
        }
    }

    // The platform only exposes this constructor to the system.
    private fun params(id: Int, network: Network? = null): JobParameters =
        JobParameters::class.java.getConstructor(
            IBinder::class.java,
            String::class.java,
            Int::class.javaPrimitiveType,
            PersistableBundle::class.java,
            Bundle::class.java,
            ClipData::class.java,
            Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Array<Uri>::class.java,
            Array<String>::class.java,
            Network::class.java,
        ).newInstance(
            null, null, id, PersistableBundle(), Bundle(), null, 0,
            false, false, false, null, null, network,
        )
}

@Implements(JobParameters::class)
class BlockingArtworkJobParameters {
    @Implementation
    protected fun dequeueWork(): JobWorkItem? {
        dequeued.countDown()
        if (!shouldBlock) return null
        try {
            CountDownLatch(1).await(5, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            interrupted.countDown()
            Thread.currentThread().interrupt()
        }
        return null
    }

    companion object {
        lateinit var dequeued: CountDownLatch
        lateinit var interrupted: CountDownLatch
        var shouldBlock: Boolean = true
    }
}

@Implements(JobParameters::class)
class HandoffArtworkJobParameters {
    @Implementation
    protected fun dequeueWork(): JobWorkItem? = when (dequeues++) {
        0 -> first
        1 -> {
            atHandoff.countDown()
            check(continueWork.await(5, TimeUnit.SECONDS))
            second
        }
        else -> null
    }

    @Implementation
    protected fun completeWork(work: JobWorkItem) = Unit

    companion object {
        lateinit var first: JobWorkItem
        lateinit var second: JobWorkItem
        lateinit var atHandoff: CountDownLatch
        lateinit var continueWork: CountDownLatch
        var dequeues: Int = 0
    }
}

@Implements(Network::class)
class RecordingArtworkNetwork {
    @RealObject private lateinit var network: Network

    @Implementation
    protected fun openConnection(url: URL): URLConnection {
        requests.add(network)
        return object : HttpURLConnection(url) {
            override fun connect() = Unit
            override fun usingProxy() = false
            override fun disconnect() = Unit
            override fun getResponseCode() = HTTP_UNAVAILABLE
        }
    }

    companion object {
        val requests = mutableListOf<Network>()
    }
}
