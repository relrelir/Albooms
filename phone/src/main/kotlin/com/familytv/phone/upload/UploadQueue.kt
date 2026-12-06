package com.familytv.phone.upload

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** One photo waiting to go to Drive. */
data class QueueItem(
    val id: String,
    /** SHA-256 of the file as shared, to skip photos sent before. */
    val sourceHash: String,
    val displayName: String,
    val mimeType: String?,
    val addedAt: Long,
    /** Filled once the photo is shrunk and ready to upload. */
    val ready: ReadyPhoto? = null,
    /** Set when the photo failed for good (for example, it cannot be read). Cleared by a retry. */
    val error: String? = null,
    /** The album chosen on the share screen; null for none. */
    val albumId: String? = null,
)

/** A photo after shrinking: what the upload and the Firestore record need. */
data class ReadyPhoto(
    val uploadName: String,
    val width: Int,
    val height: Int,
    /** From EXIF; null for photos without it (WhatsApp, screenshots). */
    val takenAtMillis: Long?,
)

/** A photo that reached Drive, for the "sent lately" list. */
data class SentPhoto(
    val driveFileId: String,
    val name: String,
    val sentAt: Long,
)

/**
 * The upload queue, kept in the app's private storage so it survives restarts:
 * each photo has a folder with its original, the shrunk copy, its thumbnail and meta.json.
 */
class UploadQueue(context: Context) {
    private val root = File(context.applicationContext.filesDir, "upload-queue")
    private val incoming = File(root, ".incoming")
    private val sentHashesFile = File(context.applicationContext.filesDir, "sent-hashes.txt")
    private val recentFile = File(context.applicationContext.filesDir, "recent-sent.json")

    fun originalFile(item: QueueItem) = File(dirOf(item.id), "original")
    fun readyFile(item: QueueItem) = File(dirOf(item.id), "photo.jpg")
    fun thumbFile(item: QueueItem) = File(dirOf(item.id), "thumb.jpg")

    /** A file to copy a shared photo into before it is known whether to keep it. */
    fun newIncomingFile(): File {
        incoming.mkdirs()
        return File(incoming, "${UUID.randomUUID()}.tmp")
    }

    @Synchronized
    fun items(): List<QueueItem> = (root.listFiles() ?: emptyArray())
        .filter { it.isDirectory && !it.name.startsWith(".") }
        .mapNotNull { dir -> runCatching { readMeta(File(dir, META)) }.getOrNull() }
        .sortedBy { it.addedAt }

    fun pending(): List<QueueItem> = items().filter { it.error == null }

    fun failed(): List<QueueItem> = items().filter { it.error != null }

    /** True if this photo was sent before, or is already waiting. */
    @Synchronized
    fun contains(sourceHash: String): Boolean =
        sourceHash in sentHashes() || items().any { it.sourceHash == sourceHash }

    /** Moves [file] (from [newIncomingFile]) into the queue. */
    @Synchronized
    fun add(file: File, sourceHash: String, displayName: String, mimeType: String?, albumId: String?): QueueItem {
        val item = QueueItem(
            id = UUID.randomUUID().toString(),
            sourceHash = sourceHash,
            displayName = displayName,
            mimeType = mimeType,
            addedAt = System.currentTimeMillis(),
            albumId = albumId,
        )
        val dir = dirOf(item.id).apply { mkdirs() }
        if (!file.renameTo(File(dir, "original"))) {
            file.copyTo(File(dir, "original"), overwrite = true)
            file.delete()
        }
        writeMeta(item)
        return item
    }

    @Synchronized
    fun update(item: QueueItem) {
        if (dirOf(item.id).isDirectory) writeMeta(item)
    }

    @Synchronized
    fun markFailed(item: QueueItem, message: String) = update(item.copy(error = message))

    /** Puts every failed photo back in line. */
    @Synchronized
    fun retryFailed() = failed().forEach { update(it.copy(error = null)) }

    @Synchronized
    fun markSent(item: QueueItem, sent: SentPhoto) {
        sentHashesFile.appendText(item.sourceHash + "\n")
        val recent = (listOf(sent) + recent()).take(RECENT_COUNT)
        writeAtomically(recentFile, JSONArray(recent.map { it.toJson() }).toString())
        dirOf(item.id).deleteRecursively()
    }

    @Synchronized
    fun recent(): List<SentPhoto> = runCatching {
        val array = JSONArray(recentFile.readText())
        List(array.length()) { i ->
            array.getJSONObject(i).let {
                SentPhoto(it.getString("id"), it.getString("name"), it.getLong("sentAt"))
            }
        }
    }.getOrDefault(emptyList())

    /** Removes copies left behind by a share that was interrupted. */
    fun cleanIncoming(olderThanMillis: Long = 60 * 60 * 1000L) {
        val cutoff = System.currentTimeMillis() - olderThanMillis
        incoming.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
    }

    private fun sentHashes(): Set<String> =
        if (sentHashesFile.exists()) sentHashesFile.readLines().filter { it.isNotBlank() }.toHashSet() else emptySet()

    private fun dirOf(id: String) = File(root, id)

    private fun writeMeta(item: QueueItem) {
        val json = JSONObject()
            .put("id", item.id)
            .put("sourceHash", item.sourceHash)
            .put("displayName", item.displayName)
            .put("mimeType", item.mimeType)
            .put("addedAt", item.addedAt)
            .put("error", item.error)
            .put("albumId", item.albumId)
        item.ready?.let {
            json.put(
                "ready",
                JSONObject()
                    .put("uploadName", it.uploadName)
                    .put("width", it.width)
                    .put("height", it.height)
                    .put("takenAt", it.takenAtMillis),
            )
        }
        writeAtomically(File(dirOf(item.id), META), json.toString())
    }

    private fun readMeta(file: File): QueueItem {
        val json = JSONObject(file.readText())
        return QueueItem(
            id = json.getString("id"),
            sourceHash = json.getString("sourceHash"),
            displayName = json.getString("displayName"),
            mimeType = json.optStringOrNull("mimeType"),
            addedAt = json.getLong("addedAt"),
            ready = json.optJSONObject("ready")?.let {
                ReadyPhoto(
                    uploadName = it.getString("uploadName"),
                    width = it.getInt("width"),
                    height = it.getInt("height"),
                    takenAtMillis = if (it.has("takenAt") && !it.isNull("takenAt")) it.getLong("takenAt") else null,
                )
            },
            error = json.optStringOrNull("error"),
            albumId = json.optStringOrNull("albumId"),
        )
    }

    private fun SentPhoto.toJson() = JSONObject().put("id", driveFileId).put("name", name).put("sentAt", sentAt)

    private fun writeAtomically(file: File, text: String) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (has(key) && !isNull(key)) getString(key) else null

    private companion object {
        const val META = "meta.json"
        const val RECENT_COUNT = 20
    }
}
