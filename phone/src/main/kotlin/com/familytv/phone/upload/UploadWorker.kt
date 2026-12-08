package com.familytv.phone.upload

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.familytv.phone.PhoneSettings
import com.familytv.phone.R
import com.familytv.phone.family.FamilyAccount
import com.familytv.phone.drive.DriveAccess
import com.familytv.phone.gallery.ThumbCache
import com.familytv.shared.drive.DriveException
import com.google.android.gms.common.api.ApiException
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Sends the queue, one photo at a time: shrink (once), upload to Drive, then write the
 * photo's record in Firestore, which tells the TV. Without network it waits; on a network
 * error WorkManager tries again later.
 */
class UploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val queue = UploadQueue(context)
    private val settings = PhoneSettings(context)
    private val access = DriveAccess(context)
    private val account = FamilyAccount(context)

    override suspend fun getForegroundInfo(): ForegroundInfo {
        // Used only on Android 11 and older, where an expedited job runs as a foreground service.
        val total = queue.pending().size.coerceAtLeast(1)
        return ForegroundInfo(UploadNotifications.ID_PROGRESS, UploadNotifications.progress(applicationContext, 0, total))
    }

    override suspend fun doWork(): Result {
        val folderId = settings.driveFolderId ?: return Result.failure().also {
            Log.e(TAG, "No Drive folder ID in this build")
        }
        val uid = account.user?.uid ?: return Result.failure().also {
            Log.i(TAG, "Not signed in to Firebase")
            UploadNotifications.needsSignIn(applicationContext)
        }
        var sent = 0
        var failed = 0
        var token: String? = null
        var tokenRetries = 0
        try {
            while (true) {
                val item = queue.pending().firstOrNull() ?: break
                val total = sent + failed + queue.pending().size
                UploadNotifications.showProgress(applicationContext, sent + failed, total)
                setProgress(workDataOf(KEY_DONE to sent + failed, KEY_TOTAL to total))

                // 1. Shrink, once. A photo that cannot be read is set aside, not retried forever.
                val ready = item.ready ?: try {
                    PhotoProcessor.process(
                        original = queue.originalFile(item),
                        ready = queue.readyFile(item),
                        thumb = queue.thumbFile(item),
                        displayName = item.displayName,
                    ).also {
                        queue.update(item.copy(ready = it))
                        queue.originalFile(item).delete()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "Cannot prepare ${item.displayName}", e)
                    queue.markFailed(item, e.message ?: e.javaClass.simpleName)
                    failed++
                    continue
                }

                // 2. A token, without any screen. If Google needs the user, the app asks next time it opens.
                val currentToken = token ?: access.silentToken(settings.accountName) ?: run {
                    Log.i(TAG, "Needs sign-in")
                    UploadNotifications.needsSignIn(applicationContext)
                    return Result.failure()
                }
                token = currentToken

                // 3. Upload, unless an earlier try already got it there (the answer may have been lost).
                val drive = access.drive(currentToken)
                val file = try {
                    drive.findByAppProperty(PROP_SOURCE_HASH, item.sourceHash)
                        ?.also { Log.i(TAG, "${item.displayName} is already in Drive as ${it.id}") }
                        ?: drive.upload(
                            parentId = folderId,
                            name = ready.uploadName,
                            mimeType = "image/jpeg",
                            content = queue.readyFile(item).readBytes(),
                            appProperties = mapOf(PROP_SOURCE_HASH to item.sourceHash),
                        )
                } catch (e: DriveException) {
                    Log.w(TAG, "Drive refused ${item.displayName}: ${e.message}")
                    when {
                        e.code == 401 && tokenRetries++ == 0 -> {
                            access.clearToken(currentToken)
                            token = null
                            continue
                        }
                        e.code == 401 -> {
                            UploadNotifications.needsSignIn(applicationContext)
                            return Result.failure()
                        }
                        e.code == 429 || e.code >= 500 || e.message.orEmpty().contains("rate", ignoreCase = true) ->
                            return retryLater()
                        e.code == 403 || e.code == 404 -> {
                            // The family folder is not shared with this account, or its ID is wrong.
                            UploadNotifications.noFolderAccess(applicationContext)
                            return Result.failure()
                        }
                        else -> {
                            queue.markFailed(item, e.message.orEmpty())
                            failed++
                            continue
                        }
                    }
                }
                Log.i(TAG, "Uploaded ${item.displayName} as ${file.id} (${ready.width}x${ready.height})")

                // 4. The record in Firestore. The TV listens for it and shows the photo within seconds.
                try {
                    withTimeout(RECORD_TIMEOUT_MILLIS) {
                        PhotoRecords.write(file.id, uid, item, ready, queue.thumbFile(item))
                    }
                    // The gallery and the remote show it without reading it back from Firestore.
                    ThumbCache.keep(applicationContext, file.id, queue.thumbFile(item))
                } catch (e: TimeoutCancellationException) {
                    Log.i(TAG, "Firestore did not answer, trying again later")
                    return retryLater()
                } catch (e: FirebaseFirestoreException) {
                    Log.w(TAG, "Firestore refused the record of ${item.displayName}: ${e.code}", e)
                    when (e.code) {
                        FirebaseFirestoreException.Code.PERMISSION_DENIED -> {
                            // Either not in the family list, or the record broke a rule.
                            val member = runCatching { account.refresh() }.getOrNull()
                            val reason = if (member == false) {
                                applicationContext.getString(R.string.upload_not_member)
                            } else {
                                applicationContext.getString(R.string.upload_record_refused, e.code.name)
                            }
                            queue.markFailed(item, reason)
                            failed++
                            continue
                        }
                        FirebaseFirestoreException.Code.UNAUTHENTICATED -> {
                            UploadNotifications.needsSignIn(applicationContext)
                            return Result.failure()
                        }
                        else -> return retryLater()
                    }
                }
                Log.i(TAG, "Sent ${item.displayName} as ${file.id}")
                queue.markSent(item, SentPhoto(file.id, ready.uploadName, System.currentTimeMillis()))
                sent++
            }
        } catch (e: CancellationException) {
            UploadNotifications.cancelProgress(applicationContext)
            throw e
        } catch (e: IOException) {
            Log.i(TAG, "Network problem, trying again later: $e")
            return retryLater()
        } catch (e: ApiException) {
            Log.i(TAG, "Google sign-in service problem, trying again later: $e")
            return retryLater()
        }
        UploadNotifications.finished(applicationContext, sent, failed)
        return Result.success()
    }

    private fun retryLater(): Result {
        UploadNotifications.cancelProgress(applicationContext)
        return Result.retry()
    }

    companion object {
        private const val TAG = "FamilyTvUpload"
        private const val WORK_NAME = "upload-queue"
        private const val RECORD_TIMEOUT_MILLIS = 30_000L
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"

        /** Marks our uploads in Drive, so a photo is never uploaded twice. */
        const val PROP_SOURCE_HASH = "sourceHash"

        /** Starts sending now, or right after the run in progress. */
        fun start(context: Context) {
            val request = OneTimeWorkRequestBuilder<UploadWorker>()
                .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        fun observe(context: Context): Flow<List<WorkInfo>> =
            WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(WORK_NAME)
    }
}
