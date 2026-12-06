package com.familytv.shared.drive

import org.json.JSONArray
import org.json.JSONObject

/** One photo file in the family Drive folder. */
data class DrivePhoto(
    val id: String,
    val name: String,
    val mimeType: String,
    /** Changes whenever the file's content changes (MD5, or the modified time). */
    val version: String,
    /** The subfolder (album) the photo is in, or null for the main folder. */
    val albumName: String?,
    /** When the photo was taken, from its EXIF data, if known. */
    val takenAtMillis: Long?,
    /** When the file was added to Drive. */
    val createdAtMillis: Long,
    /** Display name of whoever owns (uploaded) the file. */
    val ownerName: String?,
    /** Short-lived link to a copy resized by Drive. It expires after a few hours. */
    val thumbnailLink: String?,
    /** Size as shown (already turned upright), from Drive's image metadata, if known. */
    val width: Int? = null,
    val height: Int? = null,
    /** The ID of the subfolder named [albumName]. */
    val albumFolderId: String? = null,
) {
    /** The same file with the same content always gets the same key, so cached copies survive new links. */
    val cacheKey: String get() = "drive:$id:$version"

    /** Best date to show: when it was taken, otherwise when it was added. */
    val displayDateMillis: Long get() = takenAtMillis ?: createdAtMillis

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("mimeType", mimeType)
        .put("version", version)
        .putOpt("albumName", albumName)
        .putOpt("takenAt", takenAtMillis)
        .put("createdAt", createdAtMillis)
        .putOpt("ownerName", ownerName)
        .putOpt("thumbnailLink", thumbnailLink)
        .putOpt("width", width)
        .putOpt("height", height)
        .putOpt("albumFolderId", albumFolderId)

    companion object {
        fun fromJson(o: JSONObject) = DrivePhoto(
            id = o.getString("id"),
            name = o.getString("name"),
            mimeType = o.getString("mimeType"),
            version = o.getString("version"),
            albumName = o.stringOrNull("albumName"),
            takenAtMillis = if (o.isNull("takenAt")) null else o.getLong("takenAt"),
            createdAtMillis = o.getLong("createdAt"),
            ownerName = o.stringOrNull("ownerName"),
            thumbnailLink = o.stringOrNull("thumbnailLink"),
            width = if (o.isNull("width")) null else o.getInt("width"),
            height = if (o.isNull("height")) null else o.getInt("height"),
            albumFolderId = o.stringOrNull("albumFolderId"),
        )

        fun listToJson(photos: List<DrivePhoto>): String =
            JSONArray().apply { photos.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(text: String): List<DrivePhoto> {
            val array = JSONArray(text)
            return (0 until array.length()).map { fromJson(array.getJSONObject(it)) }
        }
    }
}

/** The string value of [name], or null when it is missing, null or empty. */
internal fun JSONObject.stringOrNull(name: String): String? =
    if (isNull(name)) null else optString(name).ifEmpty { null }
