package com.example.androidappbuild.widget

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.util.Log

/**
 * Schedules event-driven refreshes and a one-shot maintenance job for the widget.
 */
object WidgetRefreshScheduler {
    private const val TAG = "AndroidAppbuild"
    const val REFRESH_JOB_ID = 4201
    const val DEBOUNCE_MIN_LATENCY_MS = 3_000L
    const val DEBOUNCE_OVERRIDE_DEADLINE_MS = 8_000L
    const val MAINTENANCE_JOB_ID = 4202
    const val MAINTENANCE_ALTERNATE_JOB_ID = 4203
    const val MAINTENANCE_MIN_LATENCY_MS = 60_000L
    const val MAINTENANCE_OVERRIDE_DEADLINE_MS = 120_000L
    const val AIRPLANE_MODE_JOB_ID = 4204

    @Synchronized
    fun ensureAirplaneModeWatch(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (scheduler.getPendingJob(AIRPLANE_MODE_JOB_ID) == null) {
            rearmAirplaneModeWatch(context)
        }
    }

    fun rearmAirplaneModeWatch(context: Context): Boolean {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
        val settingUri = Settings.Global.getUriFor(Settings.Global.AIRPLANE_MODE_ON)
        val job = JobInfo.Builder(AIRPLANE_MODE_JOB_ID, ComponentName(context, WidgetRefreshJobService::class.java))
            .addTriggerContentUri(JobInfo.TriggerContentUri(settingUri, 0))
            .setTriggerContentUpdateDelay(500L)
            .setTriggerContentMaxDelay(1_000L)
            .build()
        val result = scheduler.schedule(job)
        Log.d(TAG, "WidgetRefreshScheduler: armed airplane mode watch job=$AIRPLANE_MODE_JOB_ID result=$result")
        return result == JobScheduler.RESULT_SUCCESS
    }

    fun cancelAirplaneModeWatch(context: Context) {
        context.getSystemService(JobScheduler::class.java)?.cancel(AIRPLANE_MODE_JOB_ID)
    }

    fun scheduleDebouncedRefresh(context: Context) {
        val appContext = context.applicationContext ?: context
        val jobScheduler = appContext.getSystemService(JobScheduler::class.java) ?: return
        val jobInfo = JobInfo.Builder(
            REFRESH_JOB_ID,
            ComponentName(appContext, WidgetRefreshJobService::class.java),
        )
            .setMinimumLatency(DEBOUNCE_MIN_LATENCY_MS)
            .setOverrideDeadline(DEBOUNCE_OVERRIDE_DEADLINE_MS)
            .build()
        val result = jobScheduler.schedule(jobInfo)
        Log.d(TAG, "WidgetRefreshScheduler: scheduled debounced refresh job=$REFRESH_JOB_ID result=$result")
    }

    fun cancelPendingRefresh(context: Context) {
        val appContext = context.applicationContext ?: context
        val jobScheduler = appContext.getSystemService(JobScheduler::class.java) ?: return
        jobScheduler.cancel(REFRESH_JOB_ID)
        Log.d(TAG, "WidgetRefreshScheduler: canceled pending refresh job=$REFRESH_JOB_ID")
    }

    fun isMaintenanceJob(jobId: Int): Boolean =
        jobId == MAINTENANCE_JOB_ID || jobId == MAINTENANCE_ALTERNATE_JOB_ID

    @Synchronized
    fun ensureMaintenanceScheduled(context: Context): Boolean {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
        return scheduler.getPendingJob(MAINTENANCE_JOB_ID) != null ||
            scheduler.getPendingJob(MAINTENANCE_ALTERNATE_JOB_ID) != null ||
            scheduleMaintenance(context, scheduler, MAINTENANCE_JOB_ID)
    }

    @Synchronized
    fun scheduleNextMaintenance(context: Context, currentJobId: Int): Boolean {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
        val nextJobId = nextMaintenanceJobId(currentJobId)
        return scheduler.getPendingJob(nextJobId) != null ||
            scheduleMaintenance(context, scheduler, nextJobId)
    }

    fun hasScheduledMaintenanceSuccessor(context: Context, currentJobId: Int): Boolean =
        context.getSystemService(JobScheduler::class.java)
            ?.getPendingJob(nextMaintenanceJobId(currentJobId)) != null

    @Synchronized
    fun cancelMaintenance(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        scheduler.cancel(MAINTENANCE_JOB_ID)
        scheduler.cancel(MAINTENANCE_ALTERNATE_JOB_ID)
    }

    private fun nextMaintenanceJobId(currentJobId: Int): Int =
        when (currentJobId) {
            MAINTENANCE_JOB_ID -> MAINTENANCE_ALTERNATE_JOB_ID
            MAINTENANCE_ALTERNATE_JOB_ID -> MAINTENANCE_JOB_ID
            else -> error("Unexpected widget maintenance job ID $currentJobId")
        }

    private fun scheduleMaintenance(context: Context, scheduler: JobScheduler, jobId: Int): Boolean {
        val jobInfo = JobInfo.Builder(jobId, ComponentName(context, WidgetRefreshJobService::class.java))
            .setMinimumLatency(MAINTENANCE_MIN_LATENCY_MS)
            .setOverrideDeadline(MAINTENANCE_OVERRIDE_DEADLINE_MS)
            .build()
        val result = scheduler.schedule(jobInfo)
        Log.d(TAG, "WidgetRefreshScheduler: scheduled maintenance job=$jobId result=$result")
        return result == JobScheduler.RESULT_SUCCESS
    }
}
