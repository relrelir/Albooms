package com.familytv.phone.autosend

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import com.familytv.phone.PhoneSettings
import com.familytv.phone.upload.ImportResult
import com.familytv.phone.upload.PhotoImporter
import com.familytv.phone.upload.UploadQueue
import com.familytv.phone.upload.UploadWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * "תיקייה אוטומטית": an album in the phone's gallery whose new photos go to the TV by themselves.
 *
 * Photos already in the album when it is chosen are not sent. A photo counts as new when its
 * gallery ID was not in the album before, so photos moved or copied into it count too.
 * A photo sent before (the same file) is not sent again; the upload queue checks that.
 */
object AutoFolder {
    /** An album in the phone's gallery (a folder with photos). */
    data class Bucket(val id: String, val name: String, val count: Int)

    private const val TAG = "FamilyTvAuto"
    private val IMAGES: Uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    private val lock = Mutex()

    /** Reading all the gallery's photos: READ_MEDIA_IMAGES since Android 13, storage before. */
    val permission: String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.READ_MEDIA_IMAGES
        else Manifest.permission.READ_EXTERNAL_STORAGE

    /** Also asked: without it Android removes the location from the photos. */
    val permissions: Array<String> = buildList {
        add(permission)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(Manifest.permission.ACCESS_MEDIA_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    /** False also when only some photos were allowed (Android 14): the album cannot be watched then. */
    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * Android lets the app wake up for each new photo. Without this, a phone that saw the app go
     * unused for a while (adaptive battery) may hold the sending for hours, until the app is opened.
     */
    fun runsInBackground(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    /** The gallery's albums, by name. */
    suspend fun buckets(context: Context): List<Bucket> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, Pair<String, Int>>()
        val columns = arrayOf(MediaStore.Images.Media.BUCKET_ID, MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
        context.contentResolver.query(IMAGES, columns, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: id
                found[id] = name to ((found[id]?.second ?: 0) + 1)
            }
        }
        found.map { (id, value) -> Bucket(id, value.first, value.second) }.sortedBy { it.name.lowercase() }
    }

    /** Starts watching [bucket]: what is in it now counts as already seen. */
    suspend fun choose(context: Context, bucket: Bucket, albumId: String?) = lock.withLock {
        withContext(Dispatchers.IO) {
            saveSeen(context, photoIds(context, bucket.id))
            PhoneSettings(context).apply {
                autoFolderId = bucket.id
                autoFolderName = bucket.name
                autoAlbumId = albumId
            }
            Log.i(TAG, "Watching a gallery album with ${bucket.count} photos")
        }
        AutoSendWorker.watch(context, restart = true)
    }

    suspend fun stop(context: Context) = lock.withLock {
        withContext(Dispatchers.IO) {
            PhoneSettings(context).apply {
                autoFolderId = null
                autoFolderName = null
                autoAlbumId = null
            }
            seenFile(context).delete()
            Log.i(TAG, "Stopped watching")
        }
        AutoSendWorker.stop(context)
    }

    /**
     * Puts the album's new photos in the upload queue and starts sending. Returns how many were
     * queued. A photo that could not be read is tried again next time.
     */
    suspend fun sendNew(context: Context): Int = lock.withLock {
        withContext(Dispatchers.IO) {
            val settings = PhoneSettings(context)
            val bucketId = settings.autoFolderId ?: return@withContext 0
            if (!hasPermission(context)) {
                Log.i(TAG, "No permission to read the gallery")
                return@withContext 0
            }
            val now = photoIds(context, bucketId)
            val seen = seen(context) ?: run {
                // No list of what was there (it should have been saved when the album was chosen):
                // start from now rather than send the whole album.
                Log.w(TAG, "No list of seen photos: starting from now")
                saveSeen(context, now)
                return@withContext 0
            }
            // Photos that left the album are forgotten; if one comes back, the queue knows it was sent.
            val kept = HashSet(seen.intersect(now))
            val fresh = (now - seen).sorted()
            var added = 0
            if (fresh.isNotEmpty()) {
                val queue = UploadQueue(context)
                val importer = PhotoImporter(context, queue)
                queue.cleanIncoming()
                for (id in fresh) {
                    when (val result = importer.import(ContentUris.withAppendedId(IMAGES, id), settings.autoAlbumId)) {
                        is ImportResult.Added -> {
                            added++
                            kept += id
                        }
                        is ImportResult.Duplicate -> kept += id
                        is ImportResult.Failed -> Log.w(TAG, "Could not read a new photo: ${result.reason}")
                    }
                }
                Log.i(TAG, "New in the album: ${fresh.size}, queued $added")
            }
            if (kept != seen) saveSeen(context, kept)
            if (added > 0) UploadWorker.start(context)
            added
        }
    }

    private fun photoIds(context: Context, bucketId: String): Set<Long> {
        val ids = HashSet<Long>()
        context.contentResolver.query(
            IMAGES,
            arrayOf(MediaStore.Images.Media._ID),
            "${MediaStore.Images.Media.BUCKET_ID} = ?",
            arrayOf(bucketId),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) ids += cursor.getLong(0)
        }
        return ids
    }

    private fun seenFile(context: Context) = File(context.filesDir, "auto-folder-seen.txt")

    /** Null when there is no list yet. */
    private fun seen(context: Context): Set<Long>? {
        val file = seenFile(context)
        if (!file.exists()) return null
        return file.readLines().mapNotNullTo(HashSet()) { it.trim().toLongOrNull() }
    }

    private fun saveSeen(context: Context, ids: Set<Long>) {
        val file = seenFile(context)
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(ids.sorted().joinToString("\n"))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }
}
