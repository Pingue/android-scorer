package uk.co.mfrost.scorer.sync

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uk.co.mfrost.scorer.ScorerApp

/**
 * Periodic background sync while the app is closed. It skips while the app
 * is in the foreground, where the in-app loop handles sync and can ask
 * before replacing a score that's open in the editor; and it never prompts
 * for sign-in (a token it can't mint silently is a transient failure).
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (isAppInForeground()) return Result.success()
        val drive = DriveSync(applicationContext, ScorerApp.store(applicationContext))
        if (!drive.isSignedIn()) return Result.success()
        val result = SyncCoordinator.exclusive { drive.sync() }
        return when {
            result.error == null -> Result.success()
            runAttemptCount < MAX_ATTEMPTS -> Result.retry()
            else -> Result.failure()
        }
    }

    private suspend fun isAppInForeground(): Boolean = withContext(Dispatchers.Main) {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }

    companion object {
        const val WORK_NAME = "drive-sync"
        const val INTERVAL_MINUTES = 15L // Android's floor for periodic work
        private const val MAX_ATTEMPTS = 3
    }
}
