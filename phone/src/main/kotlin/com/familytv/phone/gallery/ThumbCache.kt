package com.familytv.phone.gallery

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The thumbnails the gallery shows, decoded once and kept in memory while there is room. */
object ThumbCache {
    private val cache = object : LruCache<String, Bitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun peek(file: File): Bitmap? = cache.get(file.path)

    /** Null when the photo has no thumbnail yet. */
    suspend fun load(file: File): Bitmap? = cache.get(file.path) ?: withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext null
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        BitmapFactory.decodeFile(file.path, options)?.also { cache.put(file.path, it) }
    }

    /** Some thumbnails on disk were replaced. */
    fun clear() = cache.evictAll()

    /** About 100 thumbnails of 320 pixels. */
    private const val MAX_BYTES = 16 * 1024 * 1024
}
