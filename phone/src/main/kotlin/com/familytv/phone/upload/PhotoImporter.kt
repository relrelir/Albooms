package com.familytv.phone.upload

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest

/** What happened to one shared photo. */
sealed interface ImportResult {
    data class Added(val item: QueueItem) : ImportResult
    data class Duplicate(val name: String) : ImportResult
    data class Failed(val name: String, val reason: String) : ImportResult
}

/**
 * Copies a shared photo into the upload queue. The app may read a shared photo only while the
 * share screen is open, so the copy is made there; shrinking and uploading happen later.
 */
class PhotoImporter(context: Context, private val queue: UploadQueue) {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver

    /** Copies the photo into the queue, to be sent into [albumId] (null: no album). */
    fun import(uri: Uri, albumId: String?): ImportResult {
        val name = displayName(uri) ?: uri.lastPathSegment ?: "photo"
        val file = queue.newIncomingFile()
        val hash = try {
            openOriginal(uri).use { input ->
                val digest = MessageDigest.getInstance("SHA-256")
                DigestInputStream(input, digest).use { hashing ->
                    file.outputStream().use { out -> hashing.copyTo(out) }
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot read $uri", e)
            file.delete()
            return ImportResult.Failed(name, e.message ?: e.javaClass.simpleName)
        }
        if (queue.contains(hash)) {
            file.delete()
            return ImportResult.Duplicate(name)
        }
        return ImportResult.Added(queue.add(file, hash, name, resolver.getType(uri), albumId))
    }

    /**
     * Since Android 10 the system removes the location from gallery photos unless the app holds
     * ACCESS_MEDIA_LOCATION and asks for the original. Photos from other apps open as they are.
     */
    private fun openOriginal(uri: Uri): InputStream {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            uri.authority == MediaStore.AUTHORITY &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_MEDIA_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            try {
                resolver.openInputStream(MediaStore.setRequireOriginal(uri))?.let { return it }
            } catch (e: Exception) {
                // Seen on Android 14 for photos shared from the gallery; the shared copy still had the location.
                Log.i(TAG, "No original for $uri, reading it as shared: $e")
            }
        }
        return resolver.openInputStream(uri) ?: error("The sharing app sent an empty photo")
    }

    private fun displayName(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    private companion object {
        const val TAG = "FamilyTvImport"
    }
}
