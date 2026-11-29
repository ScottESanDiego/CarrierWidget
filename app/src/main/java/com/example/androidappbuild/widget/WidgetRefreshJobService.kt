package com.example.androidappbuild.widget

import android.app.job.JobParameters
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.util.Log

/**
 * Executes a debounced widget refresh scheduled by [WidgetRefreshScheduler], or tears down
 * network callbacks if no widget instances remain.
 */
class WidgetRefreshJobService : JobService() {

    override fun onStartJob(params: JobParameters?): Boolean {
        val appContext = applicationContext ?: this
        val ids = AppWidgetManager.getInstance(appContext)
            .getAppWidgetIds(ComponentName(appContext, CarrierWidgetProvider::class.java))
        Log.d(TAG, "WidgetRefreshJobService: onStartJob widgetCount=${ids.size}")
        if (ids.isEmpty()) {
            WidgetNetworkMonitor.unregister(appContext)
            return false
        }
        CarrierWidgetProvider.refreshWidgets(appContext, force = false) {
            Log.d(TAG, "WidgetRefreshJobService: jobFinished widgetCount=${ids.size}")
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = true

    companion object {
        private const val TAG = "AndroidAppbuild"
    }
}
