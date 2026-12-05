package com.familytv.shared.drive

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Reads the family folder through the Drive REST API (v3).
 *
 * [http] must add the access token to requests (the TV uses a service account,
 * the phone the signed-in user). Calls block, so run them on a background thread.
 */
class DriveClient(private val http: OkHttpClient) {

    /**
     * Lists every image in [rootFolderId] and in its subfolders.
     * A subfolder is an album named after it; deeper folders count as part of their top subfolder.
     */
    fun listPhotos(rootFolderId: String): List<DrivePhoto> {
        val photos = mutableListOf<DrivePhoto>()
        val folders = ArrayDeque<Pair<String, String?>>() // folder id to album name
        val seen = HashSet<String>()
        folders.add(rootFolderId to null)

        while (folders.isNotEmpty()) {
            val (folderId, album) = folders.removeFirst()
            if (!seen.add(folderId)) continue
            var pageToken: String? = null
            do {
                val url = "$API/files".toHttpUrl().newBuilder()
                    .addQueryParameter(
                        "q",
                        "'$folderId' in parents and trashed = false and " +
                            "(mimeType = '$FOLDER_MIME' or mimeType contains 'image/')",
                    )
                    .addQueryParameter("pageSize", "1000")
                    .addQueryParameter("fields", LIST_FIELDS)
                    .apply { pageToken?.let { addQueryParameter("pageToken", it) } }
                    .build()
                val page = getJson(url)
                val files = page.optJSONArray("files") ?: JSONArray()
                for (i in 0 until files.length()) {
                    val file = files.getJSONObject(i)
                    if (file.getString("mimeType") == FOLDER_MIME) {
                        folders.add(file.getString("id") to (album ?: file.getString("name")))
                    } else {
                        photos += parsePhoto(file, album)
                    }
                }
                pageToken = page.stringOrNull("nextPageToken")
            } while (pageToken != null)
        }
        return photos
    }

    /** Download link for the original file. Needs the access token. */
    fun mediaUrl(fileId: String): String = "$API/files/$fileId?alt=media"

    private fun getJson(url: HttpUrl): JSONObject {
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) throw DriveException(response.code, errorMessage(body))
            return try {
                JSONObject(body)
            } catch (e: JSONException) {
                throw IOException("Drive sent an unreadable answer", e)
            }
        }
    }

    private fun parsePhoto(file: JSONObject, album: String?): DrivePhoto {
        val modified = file.stringOrNull("modifiedTime")
        return DrivePhoto(
            id = file.getString("id"),
            name = file.getString("name"),
            mimeType = file.getString("mimeType"),
            version = file.stringOrNull("md5Checksum") ?: modified ?: "0",
            albumName = album,
            takenAtMillis = parseExifTime(file.optJSONObject("imageMediaMetadata")?.stringOrNull("time")),
            createdAtMillis = file.stringOrNull("createdTime")?.let { Instant.parse(it).toEpochMilli() } ?: 0L,
            ownerName = file.optJSONArray("owners")?.optJSONObject(0)?.stringOrNull("displayName"),
            thumbnailLink = file.stringOrNull("thumbnailLink"),
        )
    }

    companion object {
        private const val API = "https://www.googleapis.com/drive/v3"
        const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private const val LIST_FIELDS = "nextPageToken,files(id,name,mimeType,md5Checksum,createdTime," +
            "modifiedTime,thumbnailLink,imageMediaMetadata(time),owners(displayName))"

        private val SIZE_SUFFIX = Regex("=s\\d+$")
        private val EXIF_TIME = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US)

        /**
         * Link to a copy of the photo that Drive resized so its longest side is [maxSide] pixels,
         * already rotated upright and converted to JPEG. Null when Drive has no such copy yet.
         */
        fun resizedUrl(photo: DrivePhoto, maxSide: Int): String? {
            val link = photo.thumbnailLink ?: return null
            val match = SIZE_SUFFIX.find(link) ?: return null
            return link.replaceRange(match.range, "=s$maxSide")
        }

        /** EXIF times have no time zone; read them as the device's local time. */
        private fun parseExifTime(value: String?): Long? = value?.let {
            runCatching {
                LocalDateTime.parse(it, EXIF_TIME).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            }.getOrNull()
        }

        private fun errorMessage(body: String): String = try {
            JSONObject(body).getJSONObject("error").getString("message")
        } catch (e: JSONException) {
            body.take(200)
        }
    }
}

/** Drive answered with an error status, for example 403 when the folder is not shared with us. */
class DriveException(val code: Int, message: String) : IOException("Drive error $code: $message")
