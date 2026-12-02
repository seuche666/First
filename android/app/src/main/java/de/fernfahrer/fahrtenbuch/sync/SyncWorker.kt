package de.fernfahrer.fahrtenbuch.sync

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.fernfahrer.fahrtenbuch.FahrtenbuchApp
import java.util.concurrent.TimeUnit

/**
 * Abgleich im Hintergrund, sobald Netz da ist: nach einem fehlgeschlagenen Versuch (offline,
 * Tailscale aus) mit wachsender Pause wiederholt, außerdem regelmäßig etwa jede Stunde.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val manager = (applicationContext as FahrtenbuchApp).sync
        if (manager.account.value == null) return Result.success()
        manager.runner.sync()
        return when (val s = manager.state.value) {
            is SyncState.Failed -> if (s.loginProblem) Result.failure() else Result.retry()
            else -> Result.success()
        }
    }

    companion object {
        private const val TAG = "SyncWorker"
        private const val RETRY = "abgleich-nachholen"
        private const val PERIODIC = "abgleich-regelmaessig"

        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** Abgleich nachholen, sobald wieder Netz da ist. */
        fun enqueueRetry(context: Context) {
            try {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    RETRY,
                    ExistingWorkPolicy.KEEP,
                    OneTimeWorkRequestBuilder<SyncWorker>()
                        .setConstraints(online)
                        .setInitialDelay(30, TimeUnit.SECONDS)
                        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                        .build(),
                )
            } catch (e: Exception) {
                Log.w(TAG, "Abgleich konnte nicht geplant werden", e)
            }
        }

        fun schedulePeriodic(context: Context, enabled: Boolean) {
            try {
                val wm = WorkManager.getInstance(context)
                if (enabled) {
                    wm.enqueueUniquePeriodicWork(
                        PERIODIC,
                        ExistingPeriodicWorkPolicy.KEEP,
                        PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS).setConstraints(online).build(),
                    )
                } else {
                    wm.cancelUniqueWork(PERIODIC)
                    wm.cancelUniqueWork(RETRY)
                }
            } catch (e: Exception) {
                // z. B. in Tests ohne WorkManager
                Log.w(TAG, "Abgleich konnte nicht geplant werden", e)
            }
        }
    }
}
