package com.example.androidappbuild

import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.wifi.WifiInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.androidappbuild.widget.WidgetNetworkMonitor
import com.example.androidappbuild.widget.WidgetRefreshJobService
import com.example.androidappbuild.widget.WidgetRefreshScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)

        val pending = jobScheduler.allPendingJobs.filter {
            it.id == WidgetRefreshScheduler.REFRESH_JOB_ID
        }
        assertEquals(1, pending.size)
        assertEquals(3_000L, pending.single().minLatencyMillis)
        assertEquals(8_000L, pending.single().maxExecutionDelayMillis)
    }

    @Test
    fun `cancelPendingRefresh removes scheduled refresh job`() {
        WidgetRefreshScheduler.scheduleDebouncedRefresh(context)
        assertNotNull(jobScheduler.getPendingJob(WidgetRefreshScheduler.REFRESH_JOB_ID))

        WidgetRefreshScheduler.cancelPendingRefresh(context)

        assertNull(jobScheduler.getPendingJob(WidgetRefreshScheduler.REFRESH_JOB_ID))
        assertTrue(jobScheduler.allPendingJobs.none { it.id == WidgetRefreshScheduler.REFRESH_JOB_ID })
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
