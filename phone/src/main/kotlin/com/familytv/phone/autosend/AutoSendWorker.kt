package com.familytv.phone.autosend

import android.content.Context
import android.provider.MediaStore
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.familytv.phone.PhoneSettings
import java.time.Duration

/**
 * Wakes up when the phone's gallery changes (a photo taken, saved, moved) and sends the new photos
 * of the chosen album ([AutoFolder]). Android runs it a few seconds after the change, also when the
 * app is closed. A gallery-change trigger fires once, so each run sets up the next one.
 */
class AutoSendWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (PhoneSettings(applicationContext).autoFolderId == null) return Result.success()
        val queued = AutoFolder.sendNew(applicationContext)
        if (queued > 0) Log.i(TAG, "Queued $queued new photos")
        // Watch again: after this run ends, a new one waits for the next change.
        enqueue(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        return Result.success()
    }

    companion object {
        private const val TAG = "FamilyTvAuto"
        private const val WORK_NAME = "auto-folder"

        /**
         * Makes sure a run waits for the next gallery change. [restart]: replace the waiting one
         * (an album was just chosen); otherwise keep it if there is one.
         */
        fun watch(context: Context, restart: Boolean = false) {
            if (PhoneSettings(context).autoFolderId == null) return
            enqueue(context, if (restart) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP)
        }

        fun stop(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }

        private fun enqueue(context: Context, policy: ExistingWorkPolicy) {
            val constraints = Constraints.Builder()
                .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
                // Wait for a burst of changes (several photos saved together) to end.
                .setTriggerContentUpdateDelay(Duration.ofSeconds(5))
                .setTriggerContentMaxDelay(Duration.ofSeconds(30))
                .build()
            val request = OneTimeWorkRequestBuilder<AutoSendWorker>().setConstraints(constraints).build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, request)
        }
    }
}
