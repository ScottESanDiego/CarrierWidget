package com.example.androidappbuild.widget

import android.app.job.JobParameters
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Refreshes widgets from network events or from the one-shot maintenance schedule.
 */
class WidgetRefreshJobService : JobService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val runningJobs = mutableMapOf<Int, JobParameters>()

    override fun onStartJob(params: JobParameters?): Boolean {
        params ?: return false
        val jobId = params.jobId
        val widgetCount = widgetCount()
        Log.d(TAG, "WidgetRefreshJobService: onStartJob job=$jobId widgetCount=$widgetCount")
        if (widgetCount == 0) {
            WidgetRefreshScheduler.cancelPendingRefresh(this)
            WidgetRefreshScheduler.cancelMaintenance(this)
            WidgetRefreshScheduler.cancelAirplaneModeWatch(this)
            WidgetNetworkMonitor.unregister(this)
            return false
        }

        val maintenance = WidgetRefreshScheduler.isMaintenanceJob(jobId)
        if (maintenance && runningJobs.keys.any(WidgetRefreshScheduler::isMaintenanceJob)) {
            // Leave the earlier refresh running and let Android retry this one with backoff.
            runningJobs[jobId] = params
            finishJob(params, retry = true)
            return true
        }

        runningJobs[jobId] = params
        if (WidgetRefreshScheduler.isDebouncedRefresh(jobId)) {
            WidgetRefreshScheduler.onDebouncedRefreshStarted(jobId)
        }
        if (jobId != WidgetRefreshScheduler.AIRPLANE_MODE_JOB_ID) {
            WidgetRefreshScheduler.ensureAirplaneModeWatch(this)
        }
        val retryIfUnscheduled = if (maintenance) {
            // A different ID lets the next check survive process death during this refresh.
            !WidgetRefreshScheduler.scheduleNextMaintenance(this, jobId)
        } else {
            WidgetRefreshScheduler.ensureMaintenanceScheduled(this)
            false
        }
        CarrierWidgetProvider.refreshWidgets(this, force = false) {
            finishJob(params, retryIfUnscheduled)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        params ?: return false
        val jobId = params.jobId
        if (runningJobs.remove(jobId) == null) return false
        if (WidgetRefreshScheduler.isDebouncedRefresh(jobId)) {
            return WidgetRefreshScheduler.onDebouncedRefreshStopped(this, jobId, widgetCount() > 0)
        }
        if (jobId == WidgetRefreshScheduler.AIRPLANE_MODE_JOB_ID) return widgetCount() > 0
        if (!WidgetRefreshScheduler.isMaintenanceJob(jobId)) return true
        return widgetCount() > 0 &&
            !WidgetRefreshScheduler.hasScheduledMaintenanceSuccessor(this, jobId)
    }

    override fun onDestroy() {
        runningJobs.keys.filter(WidgetRefreshScheduler::isDebouncedRefresh)
            .forEach(WidgetRefreshScheduler::forgetDebouncedRefresh)
        runningJobs.clear()
        super.onDestroy()
    }

    private fun finishJob(params: JobParameters, retry: Boolean) {
        mainHandler.post {
            val jobId = params.jobId
            if (runningJobs[jobId] === params) {
                runningJobs.remove(jobId)
                val hasWidgets = widgetCount() > 0
                if (jobId == WidgetRefreshScheduler.AIRPLANE_MODE_JOB_ID && hasWidgets) {
                    // Replacing the completed content job carries changes made while it ran into the next watch.
                    if (WidgetRefreshScheduler.rearmAirplaneModeWatch(this)) return@post
                    jobFinished(params, true)
                    return@post
                }
                val debounced = WidgetRefreshScheduler.isDebouncedRefresh(jobId)
                val reschedule = if (debounced) {
                    WidgetRefreshScheduler.onDebouncedRefreshCompleted(this, jobId, hasWidgets)
                } else {
                    retry && hasWidgets
                }
                Log.d(TAG, "WidgetRefreshJobService: jobFinished job=$jobId reschedule=$reschedule")
                jobFinished(params, reschedule)
                if (debounced) {
                    // JobService posts the finish acknowledgement to this looper. A request that
                    // raced that handoff can use the released slot on the next loop turn.
                    mainHandler.post {
                        if (widgetCount() > 0) WidgetRefreshScheduler.scheduleRequestedRefresh(this)
                    }
                }
            }
        }
    }

    private fun widgetCount(): Int = AppWidgetManager.getInstance(this)
        .getAppWidgetIds(ComponentName(this, CarrierWidgetProvider::class.java)).size

    companion object {
        private const val TAG = "AndroidAppbuild"
    }
}
