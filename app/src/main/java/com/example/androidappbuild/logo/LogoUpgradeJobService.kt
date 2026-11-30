package com.example.androidappbuild.logo

import android.app.job.JobParameters
import android.app.job.JobService
import android.net.Network
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Downloads artwork independently of the broadcast and offline widget refresh jobs. */
class LogoUpgradeJobService : JobService() {
    private var running: UpgradeRun? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (params.jobId != LogoUpgradeCoordinator.JOB_ID) return false
        val run = UpgradeRun(params.network)
        running?.stop()
        running = run
        run.future = executor.submit {
            try {
                while (!run.stopped) {
                    // The scheduler handles an empty queue. It can also return null while stopping.
                    val work = params.dequeueWork() ?: break
                    if (run.stopped) break
                    LogoUpgradeCoordinator.process(applicationContext, work, run.network) { run.stopped }
                    if (!run.stopped) params.completeWork(work)
                }
            } catch (e: IllegalArgumentException) {
                // Work can be stopped by JobScheduler between the check and the binder call.
                Log.d("AndroidAppbuild", "Carrier artwork job stopped before work acknowledgement", e)
            }
        }
        return true
    }

    override fun onNetworkChanged(params: JobParameters) {
        if (params.jobId == LogoUpgradeCoordinator.JOB_ID) {
            running?.network = params.network
        }
    }

    override fun onStopJob(params: JobParameters): Boolean {
        if (params.jobId != LogoUpgradeCoordinator.JOB_ID) return false
        running?.stop()
        running = null
        return true
    }

    override fun onDestroy() {
        running?.stop()
        running = null
        super.onDestroy()
    }

    private class UpgradeRun(@Volatile var network: Network?) {
        @Volatile var stopped: Boolean = false
        var future: Future<*>? = null

        fun stop() {
            stopped = true
            future?.cancel(true)
        }
    }

    private companion object {
        val executor = Executors.newSingleThreadExecutor()
    }
}
