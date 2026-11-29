package com.example.androidappbuild.widget

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.util.Log

/**
 * Schedules and cancels a coalesced 3-8s debounced [JobScheduler] refresh for the widget.
 */
object WidgetRefreshScheduler {
    private const val TAG = "AndroidAppbuild"
    const val REFRESH_JOB_ID = 4201
    const val DEBOUNCE_MIN_LATENCY_MS = 3_000L
    const val DEBOUNCE_OVERRIDE_DEADLINE_MS = 8_000L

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
}
