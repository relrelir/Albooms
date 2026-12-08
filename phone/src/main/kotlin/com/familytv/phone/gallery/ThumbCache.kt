package com.familytv.phone.gallery

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import com.familytv.shared.FirestoreNames
import com.familytv.shared.FirestoreNames.Thumb
import com.google.firebase.Firebase
import com.google.firebase.firestore.firestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The thumbnails the phone shows (thumbs/{photoId} in Firestore). Each one is read from Firestore
 * the first time it is shown and then kept on the phone (files/catalog/thumbs), so scrolling the
 * gallery again reads nothing. Decoded ones stay in memory while there is room.
 */
object ThumbCache {
    private const val TAG = "FamilyTvGallery"

    private val cache = object : LruCache<String, Bitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** Photos that have no thumbnail in Firestore, not asked for again until [forgetMissing]. */
    private val missing = ConcurrentHashMap.newKeySet<String>()

    /** Where the phone keeps the thumbnail of [photoId]. */
    fun file(context: Context, photoId: String) = File(context.filesDir, "catalog/thumbs/$photoId.jpg")

    fun peek(file: File): Bitmap? = cache.get(file.path)

    /** Null when the photo has no thumbnail, or it is not on the phone yet and there is no connection. */
    suspend fun load(photoId: String, file: File): Bitmap? {
        cache.get(file.path)?.let { return it }
        val onPhone = withContext(Dispatchers.IO) { file.exists() }
        if (!onPhone && !fetch(photoId, file)) return null
        return withContext(Dispatchers.IO) {
            val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
            BitmapFactory.decodeFile(file.path, options)?.also { cache.put(file.path, it) }
        }
    }

    /** Keeps a thumbnail this phone made itself (a photo it sent), so it is never read back. */
    suspend fun keep(context: Context, photoId: String, thumb: File) = withContext(Dispatchers.IO) {
        runCatching { save(file(context, photoId), thumb.readBytes()) }
            .onFailure { Log.w(TAG, "Could not keep the thumbnail of $photoId", it) }
    }

    /** New records came in: their thumbnails may be there now. */
    fun forgetMissing() = missing.clear()

    private suspend fun fetch(photoId: String, file: File): Boolean {
        if (photoId in missing) return false
        return try {
            val bytes = Firebase.firestore.collection(FirestoreNames.THUMBS).document(photoId).get().await()
                .getBlob(Thumb.THUMB)?.toBytes()
            if (bytes == null) {
                missing += photoId
                false
            } else {
                withContext(Dispatchers.IO) { save(file, bytes) }
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the thumbnail of $photoId", e)
            false
        }
    }

    private fun save(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    /** About 100 thumbnails of 320 pixels. */
    private const val MAX_BYTES = 16 * 1024 * 1024
}
