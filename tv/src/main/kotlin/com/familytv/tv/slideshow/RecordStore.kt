package com.familytv.tv.slideshow

import android.content.Context
import android.util.Log
import com.google.firebase.Timestamp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What the TV knows about the photo records in Firestore, saved on the device:
 * which records exist (so it adds records only for Drive files that have none), which photos are
 * hidden (skipped even when the TV starts offline), and the newest change already seen (the
 * listener asks only for changes after it).
 *
 * The first time there is no saved file: the TV reads every record once ([caughtUp] is false until then).
 */
class RecordStore(context: Context) {
    private val file = File(context.filesDir, "records.json")
    private val known = HashSet<String>()
    private val hidden = HashSet<String>()
    private var seen = Timestamp(0, 0)

    /** Every record was read at least once, so [knows] is reliable. */
    var caughtUp = false
        private set

    init {
        try {
            if (file.exists()) {
                val o = JSONObject(file.readText())
                caughtUp = o.optBoolean("caughtUp")
                seen = Timestamp(o.optLong("seenSeconds"), o.optInt("seenNanos"))
                o.optJSONArray("known")?.let { arr -> repeat(arr.length()) { known += arr.getString(it) } }
                o.optJSONArray("hidden")?.let { arr -> repeat(arr.length()) { hidden += arr.getString(it) } }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the saved records; reading them all again", e)
            known.clear()
            hidden.clear()
            caughtUp = false
            seen = Timestamp(0, 0)
        }
    }

    @Synchronized fun lastSeen(): Timestamp = seen

    @Synchronized fun hiddenIds(): Set<String> = hidden.toSet()

    @Synchronized fun knows(id: String): Boolean = id in known

    /** Applies records read from Firestore and saves. Returns the hidden photos after the change. */
    @Synchronized
    fun apply(changed: List<Record>, removed: List<String>, complete: Boolean): Set<String> {
        for (record in changed) {
            known += record.id
            if (record.hidden) hidden += record.id else hidden -= record.id
            record.updatedAt?.let { if (it > seen) seen = it }
        }
        known -= removed.toSet()
        hidden -= removed.toSet()
        if (complete) caughtUp = true
        save()
        return hidden.toSet()
    }

    /** Records the TV itself has just created. */
    @Synchronized
    fun addKnown(ids: Collection<String>) {
        if (ids.isEmpty()) return
        known += ids
        save()
    }

    private fun save() {
        val o = JSONObject()
            .put("caughtUp", caughtUp)
            .put("seenSeconds", seen.seconds)
            .put("seenNanos", seen.nanoseconds)
            .put("known", JSONArray(known.toList()))
            .put("hidden", JSONArray(hidden.toList()))
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(file)
    }

    /** The parts of photos/{id} the TV keeps. [updatedAt] is null while a write is still pending. */
    data class Record(val id: String, val hidden: Boolean, val updatedAt: Timestamp?)

    private companion object {
        const val TAG = "FamilyTvLink"
    }
}
