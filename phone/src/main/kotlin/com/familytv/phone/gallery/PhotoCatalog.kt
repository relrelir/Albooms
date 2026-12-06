package com.familytv.phone.gallery

import android.content.Context
import android.util.Log
import com.familytv.shared.FirestoreNames
import com.familytv.shared.FirestoreNames.Photo
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.firestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** One family photo as the gallery shows it. [uploaderUid] is null for a file added to Drive without the app. */
data class CatalogPhoto(
    val id: String,
    val albumId: String?,
    val uploaderUid: String?,
    val hidden: Boolean,
    /** When it was taken, or else when it was sent. */
    val dateMillis: Long,
    val thumb: File,
)

/**
 * The family's photo records, kept on the phone with their thumbnails, so opening the gallery reads
 * only what changed since the last time (photos where updatedAt is newer), never the whole
 * collection again. The first time, it reads every record once.
 */
class PhotoCatalog(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "catalog")
    private val thumbs = File(dir, "thumbs")
    private val file = File(dir, "records.json")
    private val lock = Mutex()
    private val photos = LinkedHashMap<String, CatalogPhoto>()
    private var seen = Timestamp(0, 0)
    private var loaded = false

    suspend fun all(): List<CatalogPhoto> = lock.withLock {
        load()
        photos.values.toList()
    }

    /** Reads the records changed since last time. Returns how many changed. Throws without a connection. */
    suspend fun refresh(): Int = lock.withLock {
        load()
        var changed = 0
        while (true) {
            val page = Firebase.firestore.collection(FirestoreNames.PHOTOS)
                .whereGreaterThan(Photo.UPDATED_AT, seen)
                .orderBy(Photo.UPDATED_AT, Query.Direction.ASCENDING)
                .limit(PAGE)
                // Only the server: a cached answer could move [seen] past changes it does not have.
                .get(Source.SERVER).await()
            withContext(Dispatchers.IO) {
                thumbs.mkdirs()
                for (doc in page.documents) {
                    val thumb = File(thumbs, "${doc.id}.jpg")
                    doc.getBlob(Photo.THUMB)?.toBytes()?.let { thumb.writeBytes(it) }
                    val date = doc.getTimestamp(Photo.TAKEN_AT) ?: doc.getTimestamp(Photo.UPLOADED_AT)
                    photos[doc.id] = CatalogPhoto(
                        id = doc.id,
                        albumId = doc.getString(Photo.ALBUM_ID),
                        uploaderUid = doc.getString(Photo.UPLOADER_UID),
                        hidden = doc.getBoolean(Photo.HIDDEN) == true,
                        dateMillis = date?.toDate()?.time ?: 0L,
                        thumb = thumb,
                    )
                    doc.getTimestamp(Photo.UPDATED_AT)?.let { if (it > seen) seen = it }
                }
            }
            changed += page.size()
            if (page.size() < PAGE) break
        }
        if (changed > 0) withContext(Dispatchers.IO) { save() }
        Log.i(TAG, "Gallery: $changed records changed, ${photos.size} in all")
        changed
    }

    /** A change this phone just made; the next [refresh] brings Firestore's copy anyway. */
    suspend fun update(id: String, change: (CatalogPhoto) -> CatalogPhoto) = lock.withLock {
        photos[id]?.let { photos[id] = change(it) }
    }

    private suspend fun load() {
        if (loaded) return
        withContext(Dispatchers.IO) {
            try {
                if (file.exists()) {
                    val o = JSONObject(file.readText())
                    seen = Timestamp(o.getLong("seenSeconds"), o.getInt("seenNanos"))
                    val saved = o.getJSONObject("photos")
                    for (id in saved.keys()) {
                        val p = saved.getJSONObject(id)
                        photos[id] = CatalogPhoto(
                            id = id,
                            albumId = p.stringOrNull("a"),
                            uploaderUid = p.stringOrNull("u"),
                            hidden = p.optBoolean("h"),
                            dateMillis = p.optLong("d"),
                            thumb = File(thumbs, "$id.jpg"),
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not read the saved gallery; reading it all again", e)
                photos.clear()
                seen = Timestamp(0, 0)
            }
        }
        loaded = true
    }

    private fun save() {
        val saved = JSONObject()
        for (p in photos.values) {
            saved.put(
                p.id,
                JSONObject().putOpt("a", p.albumId).putOpt("u", p.uploaderUid).put("h", p.hidden).put("d", p.dateMillis),
            )
        }
        val o = JSONObject().put("seenSeconds", seen.seconds).put("seenNanos", seen.nanoseconds).put("photos", saved)
        dir.mkdirs()
        val tmp = File(dir, "records.json.tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    private fun JSONObject.stringOrNull(key: String): String? = if (isNull(key)) null else optString(key)

    private companion object {
        const val TAG = "FamilyTvGallery"
        const val PAGE = 300L
    }
}
