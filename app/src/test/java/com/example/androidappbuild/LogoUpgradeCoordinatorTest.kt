package com.example.androidappbuild

import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.androidappbuild.logo.LogoRequests
import com.example.androidappbuild.logo.LogoUpgradeCoordinator
import com.example.androidappbuild.logo.LogoUpgradeJobService
import com.example.androidappbuild.network.CarrierIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [37])
class LogoUpgradeCoordinatorTest {
    @Test
    fun `preview and widget share one pending lookup and back off on transient errors`() {
        var elapsed = 0L
        val requests = LogoRequests { elapsed }
        var enqueued = 0
        fun request(generation: Long = 0) = requests.enqueue("carrier-key", generation) {
            enqueued++
            true
        }

        assertTrue(request())
        assertTrue(request())
        assertEquals(1, enqueued)

        requests.finish("carrier-key", 0, networkError = true)
        assertFalse(request())
        requests.finish("carrier-key", 0, networkError = null)
        assertFalse(request())
        elapsed += LogoRequests.BACKOFF_MS
        assertTrue(request())
        assertEquals(2, enqueued)

        requests.finish("carrier-key", 0, networkError = true)
        assertTrue(request(generation = 1))
        assertEquals(3, enqueued)
    }

    @Test
    fun `logo job waits for network and does not set a deadline override`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scheduler = context.getSystemService(JobScheduler::class.java)!!
        assertTrue(LogoUpgradeCoordinator.request(context, CarrierIdentity("Scheduler Test Carrier")))
        val job = scheduler.getPendingJob(LogoUpgradeCoordinator.JOB_ID)
        assertNotNull(job)
        assertEquals(ComponentName(context, LogoUpgradeJobService::class.java), job!!.service)
        assertTrue(job.requiredNetwork!!.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        assertEquals(0L, job.maxExecutionDelayMillis)
    }
}
