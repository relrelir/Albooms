package com.familytv.tv.slideshow

import android.content.Context
import android.util.Log
import com.google.firebase.Timestamp
import org.json.JSONObject
import java.io.File

/** What the TV keeps of photos/{id}. [uploaderUid] is null for a file added to Drive without the app. */
data class RecordInfo(val hidden: Boolean, val albumId: String?, val uploaderUid: String?)

/** albums/{id}. [driveFolderId] is set for an album made from a Drive subfolder. */
data class AlbumInfo(val id: String, val name: String, val driveFolderId: String?)

/**
 * What the TV knows about the photo records in Firestore, saved on the device: which records
 * exist (so it adds records only for Drive files that have none), which photos are hidden (skipped
 * even when the TV starts offline), their album and sender, and the newest change already seen
 * (the listener asks only for changes after it).
 *
 * The first time, or after a format change, there is no usable file: the TV reads every record
 * once ([caughtUp] is false until then).
 */
class RecordStore(context: Context) {
    private val file = File(context.filesDir, "records.json")
    private val records = HashMap<String, RecordInfo>()
    private var seen = Timestamp(0, 0)

    /** Every record was read at least once, so [knows] is reliable. */
    var caughtUp = false
        private set

    init {
        try {
            if (file.exists()) {
                val o = JSONObject(file.readText())
                if (o.optInt("version") == VERSION) {
                    caughtUp = o.optBoolean("caughtUp")
                    seen = Timestamp(o.optLong("seenSeconds"), o.optInt("seenNanos"))
                    val saved = o.getJSONObject("records")
                    for (id in saved.keys()) {
                        val r = saved.getJSONObject(id)
                        records[id] = RecordInfo(r.optBoolean("h"), r.stringOrNull("a"), r.stringOrNull("u"))
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the saved records; reading them all again", e)
            records.clear()
            caughtUp = false
            seen = Timestamp(0, 0)
        }
    }

    @Synchronized fun lastSeen(): Timestamp = seen

    @Synchronized fun all(): Map<String, RecordInfo> = records.toMap()

    @Synchronized fun knows(id: String): Boolean = id in records

    /** Applies records read from Firestore and saves. Returns all records after the change. */
    @Synchronized
    fun apply(changed: List<Record>, removed: List<String>, complete: Boolean): Map<String, RecordInfo> {
        for (record in changed) {
            records[record.id] = record.info
            record.updatedAt?.let { if (it > seen) seen = it }
        }
        removed.forEach(records::remove)
        if (complete) caughtUp = true
        save()
        return records.toMap()
    }

    /** Records the TV itself has just created. */
    @Synchronized
    fun addCreated(created: Map<String, RecordInfo>): Map<String, RecordInfo> {
        if (created.isNotEmpty()) {
            records.putAll(created)
            save()
        }
        return records.toMap()
    }

    private fun save() {
        val saved = JSONObject()
        for ((id, r) in records) {
            saved.put(id, JSONObject().put("h", r.hidden).putOpt("a", r.albumId).putOpt("u", r.uploaderUid))
        }
        val o = JSONObject()
            .put("version", VERSION)
            .put("caughtUp", caughtUp)
            .put("seenSeconds", seen.seconds)
            .put("seenNanos", seen.nanoseconds)
            .put("records", saved)
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(file)
    }

    /** A record read from Firestore. [updatedAt] is null while a write is still pending. */
    data class Record(val id: String, val info: RecordInfo, val updatedAt: Timestamp?)

    private fun JSONObject.stringOrNull(key: String): String? = if (isNull(key)) null else optString(key)

    private companion object {
        const val TAG = "FamilyTvLink"
        /** 2: album and sender added (stage 7). An older file is read again from Firestore. */
        const val VERSION = 2
    }
}
