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
import com.example.androidappbuild.widget.CarrierWidgetProvider
import com.example.androidappbuild.widget.WidgetRefreshJobService
import com.example.androidappbuild.widget.WidgetRefreshScheduler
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
import org.robolectric.util.ReflectionHelpers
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
    private fun params(id: Int): JobParameters =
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
            false, false, false, null, null, null,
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
