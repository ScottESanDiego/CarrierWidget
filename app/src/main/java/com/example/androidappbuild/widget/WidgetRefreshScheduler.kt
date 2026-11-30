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
    internal const val REFRESH_ALTERNATE_JOB_ID = 4206
    const val DEBOUNCE_MIN_LATENCY_MS = 3_000L
    const val DEBOUNCE_OVERRIDE_DEADLINE_MS = 8_000L
    const val MAINTENANCE_JOB_ID = 4202
    const val MAINTENANCE_ALTERNATE_JOB_ID = 4203
    const val MAINTENANCE_MIN_LATENCY_MS = 60_000L
    const val MAINTENANCE_OVERRIDE_DEADLINE_MS = 120_000L
    const val AIRPLANE_MODE_JOB_ID = 4204
    private val refreshJobIds = listOf(REFRESH_JOB_ID, REFRESH_ALTERNATE_JOB_ID)
    private val runningRefreshJobs = mutableSetOf<Int>()
    private val completingRefreshJobs = mutableSetOf<Int>()
    private var refreshRequested = false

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

    @Synchronized
    fun scheduleDebouncedRefresh(context: Context) {
        refreshRequested = !ensureQueuedRefresh(context)
    }

    internal fun isDebouncedRefresh(jobId: Int): Boolean = jobId in refreshJobIds

    @Synchronized
    internal fun onDebouncedRefreshStarted(jobId: Int) {
        completingRefreshJobs.remove(jobId)
        runningRefreshJobs.add(jobId)
    }

    @Synchronized
    internal fun onDebouncedRefreshCompleted(context: Context, jobId: Int, hasWidgets: Boolean): Boolean {
        runningRefreshJobs.remove(jobId)
        val retry = hasWidgets && refreshRequested && !ensureQueuedRefresh(context, excluding = jobId)
        if (!retry) completingRefreshJobs.add(jobId)
        refreshRequested = false
        return retry
    }

    @Synchronized
    internal fun onDebouncedRefreshStopped(context: Context, jobId: Int, hasWidgets: Boolean): Boolean {
        runningRefreshJobs.remove(jobId)
        refreshRequested = false
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val retry = hasWidgets && (scheduler == null || scheduledRefreshJobs(scheduler).none {
            it != jobId && isQueuedRefresh(it)
        })
        if (!retry) completingRefreshJobs.add(jobId)
        return retry
    }

    @Synchronized
    internal fun scheduleRequestedRefresh(context: Context) {
        if (refreshRequested) refreshRequested = !ensureQueuedRefresh(context)
    }

    private fun ensureQueuedRefresh(context: Context, excluding: Int? = null): Boolean {
        val appContext = context.applicationContext ?: context
        val jobScheduler = appContext.getSystemService(JobScheduler::class.java) ?: return false
        val candidates = refreshJobIds.filter { it != excluding }
        val scheduled = scheduledRefreshJobs(jobScheduler)
        if (scheduled.any { it != excluding && isQueuedRefresh(it) }) return true
        val jobId = candidates.firstOrNull { it !in scheduled && it !in runningRefreshJobs } ?: return false
        val jobInfo = JobInfo.Builder(
            jobId,
            ComponentName(appContext, WidgetRefreshJobService::class.java),
        )
            .setMinimumLatency(DEBOUNCE_MIN_LATENCY_MS)
            .setOverrideDeadline(DEBOUNCE_OVERRIDE_DEADLINE_MS)
            .build()
        val result = jobScheduler.schedule(jobInfo)
        Log.d(TAG, "WidgetRefreshScheduler: scheduled debounced refresh job=$jobId result=$result")
        return result == JobScheduler.RESULT_SUCCESS
    }

    private fun scheduledRefreshJobs(scheduler: JobScheduler): List<Int> =
        refreshJobIds.filter { scheduler.getPendingJob(it) != null }.also {
            completingRefreshJobs.retainAll(it.toSet())
        }

    private fun isQueuedRefresh(jobId: Int): Boolean =
        jobId !in runningRefreshJobs && jobId !in completingRefreshJobs

    @Synchronized
    internal fun forgetDebouncedRefresh(jobId: Int) {
        runningRefreshJobs.remove(jobId)
    }

    @Synchronized
    fun cancelPendingRefresh(context: Context) {
        refreshRequested = false
        runningRefreshJobs.clear()
        completingRefreshJobs.clear()
        val appContext = context.applicationContext ?: context
        val jobScheduler = appContext.getSystemService(JobScheduler::class.java) ?: return
        refreshJobIds.forEach(jobScheduler::cancel)
        Log.d(TAG, "WidgetRefreshScheduler: canceled pending refresh jobs")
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
