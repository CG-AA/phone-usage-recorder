package com.lamb.phoneusage

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** The unattended run. Android starts the app for it, it works for a few seconds, and the app ends. */
class HarvestWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result =
        try {
            Harvester.run(applicationContext)
            Result.success()
        } catch (e: Exception) {
            Harvester.recordError(applicationContext, e)
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
}

object Schedule {
    const val NAME = "harvest"
    const val PERIOD_HOURS = 12L

    /** Makes sure the 12-hour schedule exists. Safe to call any number of times. */
    fun ensure(context: Context) {
        val request = PeriodicWorkRequest.Builder(HarvestWorker::class.java, PERIOD_HOURS, TimeUnit.HOURS).build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** When Android plans the next run, in epoch milliseconds, or null if nothing is planned. */
    fun nextRun(context: Context): Long? =
        try {
            WorkManager.getInstance(context).getWorkInfosForUniqueWork(NAME).get()
                .firstOrNull { !it.state.isFinished }
                ?.nextScheduleTimeMillis
                ?.takeIf { it != Long.MAX_VALUE }
        } catch (e: Exception) {
            null
        }
}

/** Android drops an app's schedule when the app is updated; this puts it back. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) Schedule.ensure(context)
    }
}
