package com.example.androidappbuild

import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.wifi.WifiInfo
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.androidappbuild.widget.WidgetNetworkMonitor
import com.example.androidappbuild.widget.WidgetRefreshJobService
import com.example.androidappbuild.widget.WidgetRefreshScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [37])
class WidgetRefreshSchedulerTest {

    private lateinit var context: Context
    private lateinit var jobScheduler: JobScheduler

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        jobScheduler = context.getSystemService(JobScheduler::class.java)!!
        jobScheduler.cancelAll()
        WidgetRefreshScheduler.cancelPendingRefresh(context)
    }

    @Test
    fun `scheduleDebouncedRefresh schedules job 4201 with 3s min latency and 8s deadline`() {
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)

        val job = jobScheduler.getPendingJob(WidgetRefreshScheduler.REFRESH_JOB_ID)
        assertNotNull(job)
        assertEquals(4201, job!!.id)
        assertEquals(ComponentName(context, WidgetRefreshJobService::class.java), job.service)
        assertEquals(3_000L, job.minLatencyMillis)
        assertEquals(8_000L, job.maxExecutionDelayMillis)
    }

    @Test
    fun `three rapid scheduleDebouncedRefresh calls coalesce into one pending job`() {
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)
        val first = checkNotNull(jobScheduler.getPendingJob(WidgetRefreshScheduler.REFRESH_JOB_ID))
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)

        val pending = jobScheduler.allPendingJobs.filter {
            it.id == WidgetRefreshScheduler.REFRESH_JOB_ID
        }
        assertEquals(1, pending.size)
        assertSame(first, pending.single())
        assertEquals(3_000L, pending.single().minLatencyMillis)
        assertEquals(8_000L, pending.single().maxExecutionDelayMillis)
    }

    @Test
    fun `events during a refresh queue one successor without replacing the running job`() {
        val initialId = WidgetRefreshScheduler.REFRESH_JOB_ID
        val successorId = WidgetRefreshScheduler.REFRESH_ALTERNATE_JOB_ID
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)
        val initial = checkNotNull(jobScheduler.getPendingJob(initialId))
        WidgetRefreshScheduler.onDebouncedRefreshStarted(initialId)

        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)
        val successor = checkNotNull(jobScheduler.getPendingJob(successorId))
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)

        assertSame(initial, jobScheduler.getPendingJob(initialId))
        assertSame(successor, jobScheduler.getPendingJob(successorId))
        assertEquals(3_000L, successor.minLatencyMillis)
        assertEquals(8_000L, successor.maxExecutionDelayMillis)
        assertFalse(WidgetRefreshScheduler.onDebouncedRefreshStopped(context, initialId, hasWidgets = true))
    }

    @Test
    fun `a late event still queues a refresh before Android acknowledges completion`() {
        val initialId = WidgetRefreshScheduler.REFRESH_JOB_ID
        val successorId = WidgetRefreshScheduler.REFRESH_ALTERNATE_JOB_ID
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)
        WidgetRefreshScheduler.onDebouncedRefreshStarted(initialId)
        assertFalse(WidgetRefreshScheduler.onDebouncedRefreshCompleted(context, initialId, hasWidgets = true))

        // The completed job is still visible through JobScheduler until its acknowledgement.
        assertNotNull(jobScheduler.getPendingJob(initialId))
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)
        assertNotNull(jobScheduler.getPendingJob(successorId))
    }

    @Test
    fun `overlapping refreshes ask Android to retry if neither slot can accept a new request`() {
        val initialId = WidgetRefreshScheduler.REFRESH_JOB_ID
        val successorId = WidgetRefreshScheduler.REFRESH_ALTERNATE_JOB_ID
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)
        WidgetRefreshScheduler.onDebouncedRefreshStarted(initialId)
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)
        WidgetRefreshScheduler.onDebouncedRefreshStarted(successorId)
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)

        assertTrue(WidgetRefreshScheduler.onDebouncedRefreshCompleted(context, initialId, hasWidgets = true))
        assertFalse(WidgetRefreshScheduler.onDebouncedRefreshCompleted(context, successorId, hasWidgets = true))
    }

    @Test
    fun `cancelPendingRefresh removes scheduled refresh job`() {
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)
        assertNotNull(jobScheduler.getPendingJob(WidgetRefreshScheduler.REFRESH_JOB_ID))
        WidgetRefreshScheduler.onDebouncedRefreshStarted(WidgetRefreshScheduler.REFRESH_JOB_ID)
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)

        WidgetRefreshScheduler.cancelPendingRefresh(context)

        assertNull(jobScheduler.getPendingJob(WidgetRefreshScheduler.REFRESH_JOB_ID))
        assertTrue(jobScheduler.allPendingJobs.none { WidgetRefreshScheduler.isDebouncedRefresh(it.id) })
    }

    @Test
    fun `airplane mode watch observes only the system setting and can be rearmed`() {
        val jobId = WidgetRefreshScheduler.AIRPLANE_MODE_JOB_ID
        WidgetRefreshScheduler.ensureAirplaneModeWatch(context)
        WidgetRefreshScheduler.ensureAirplaneModeWatch(context)

        val watch = checkNotNull(jobScheduler.getPendingJob(jobId))
        val trigger = checkNotNull(watch.triggerContentUris).single()
        assertEquals(Settings.Global.getUriFor(Settings.Global.AIRPLANE_MODE_ON), trigger.uri)
        assertEquals(0, trigger.flags)
        assertEquals(500L, watch.triggerContentUpdateDelay)
        assertEquals(1_000L, watch.triggerContentMaxDelay)
        assertNull(watch.requiredNetwork)
        assertFalse(watch.isPeriodic)
        assertTrue(WidgetRefreshScheduler.rearmAirplaneModeWatch(context))
        assertEquals(listOf(jobId), jobScheduler.allPendingJobs.map { it.id })
    }

    @Test
    fun `maintenance uses a one-shot 60 to 120 second window independently of quick refresh`() {
        assertTrue(WidgetRefreshScheduler.ensureMaintenanceScheduled(context))
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)

        val maintenance = checkNotNull(jobScheduler.getPendingJob(4202))
        val refresh = checkNotNull(jobScheduler.getPendingJob(4201))
        assertEquals(ComponentName(context, WidgetRefreshJobService::class.java), maintenance.service)
        assertFalse(maintenance.isPeriodic)
        assertEquals(60_000L, maintenance.minLatencyMillis)
        assertEquals(120_000L, maintenance.maxExecutionDelayMillis)
        assertNull(maintenance.requiredNetwork)
        assertEquals(3_000L, refresh.minLatencyMillis)
        assertEquals(8_000L, refresh.maxExecutionDelayMillis)

        WidgetRefreshScheduler.cancelPendingRefresh(context)
        assertEquals(listOf(4202), jobScheduler.allPendingJobs.map { it.id })
    }

    @Test
    fun `maintenance bootstrap and repeated successor scheduling keep the existing job`() {
        assertTrue(WidgetRefreshScheduler.ensureMaintenanceScheduled(context))
        assertTrue(WidgetRefreshScheduler.ensureMaintenanceScheduled(context))
        assertEquals(listOf(4202), jobScheduler.allPendingJobs.map { it.id })

        assertTrue(WidgetRefreshScheduler.scheduleNextMaintenance(context, 4202))
        val successor = checkNotNull(jobScheduler.getPendingJob(4203))
        assertEquals(60_000L, successor.minLatencyMillis)
        assertEquals(120_000L, successor.maxExecutionDelayMillis)
        assertFalse(successor.isPeriodic)
        assertNull(successor.requiredNetwork)
        assertEquals(setOf(4202, 4203), jobScheduler.allPendingJobs.map { it.id }.toSet())

        // Removing the completed job leaves only its successor scheduled.
        jobScheduler.cancel(4202)
        assertTrue(WidgetRefreshScheduler.scheduleNextMaintenance(context, 4202))
        assertTrue(WidgetRefreshScheduler.ensureMaintenanceScheduled(context))
        assertEquals(listOf(4203), jobScheduler.allPendingJobs.map { it.id })
        assertTrue(WidgetRefreshScheduler.scheduleNextMaintenance(context, 4203))
        assertEquals(setOf(4202, 4203), jobScheduler.allPendingJobs.map { it.id }.toSet())
    }

    @Test
    fun `wifiCapabilitiesSignature ignores RSSI noise and detects SSID changes`() {
        assertNull(WidgetNetworkMonitor.wifiCapabilitiesSignature(null))

        val strongSignal = WifiInfo.Builder()
            .setSsid("HomeWiFi7".toByteArray())
            .setRssi(-45)
            .build()
        val weakSignal = WifiInfo.Builder()
            .setSsid("HomeWiFi7".toByteArray())
            .setRssi(-78)
            .build()
        val differentSsid = WifiInfo.Builder()
            .setSsid("OfficeWiFi".toByteArray())
            .setRssi(-45)
            .build()

        val sigStrong = WidgetNetworkMonitor.wifiCapabilitiesSignature(strongSignal)
        val sigWeak = WidgetNetworkMonitor.wifiCapabilitiesSignature(weakSignal)
        val sigDifferent = WidgetNetworkMonitor.wifiCapabilitiesSignature(differentSsid)

        assertNotNull(sigStrong)
        assertEquals(sigStrong, sigWeak)
        assertNotEquals(sigStrong, sigDifferent)
    }
}
