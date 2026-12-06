package com.familytv.shared.drive

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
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
 * Reads and writes the family folder through the Drive REST API (v3).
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
        val folders = ArrayDeque<Folder>()
        val seen = HashSet<String>()
        folders.add(Folder(rootFolderId, albumId = null, albumName = null))

        while (folders.isNotEmpty()) {
            val folder = folders.removeFirst()
            val folderId = folder.id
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
                        // A top subfolder is an album; deeper ones belong to it.
                        val id = file.getString("id")
                        folders.add(
                            if (folder.albumId != null) Folder(id, folder.albumId, folder.albumName)
                            else Folder(id, albumId = id, albumName = file.getString("name")),
                        )
                    } else {
                        photos += parsePhoto(file, folder)
                    }
                }
                pageToken = page.stringOrNull("nextPageToken")
            } while (pageToken != null)
        }
        return photos
    }

    /** Download link for the original file. Needs the access token. */
    fun mediaUrl(fileId: String): String = "$API/files/$fileId?alt=media"

    /** Downloads [url], for example a small copy from [resizedUrl]. */
    fun download(url: String): ByteArray =
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw DriveException(response.code, "download failed")
            response.body.bytes()
        }

    /** Name and type of one file or folder, and whether we may add files to it. */
    fun fileInfo(fileId: String): DriveFile {
        val url = "$API/files/$fileId".toHttpUrl().newBuilder()
            .addQueryParameter("fields", FILE_FIELDS)
            .build()
        return parseFile(getJson(url))
    }

    /**
     * Creates a file in [parentId] in one request (multipart upload).
     * [appProperties] are private to this app; [findByAppProperty] searches them.
     */
    fun upload(
        parentId: String,
        name: String,
        mimeType: String,
        content: ByteArray,
        appProperties: Map<String, String> = emptyMap(),
    ): DriveFile {
        val metadata = JSONObject()
            .put("name", name)
            .put("mimeType", mimeType)
            .put("parents", JSONArray().put(parentId))
        if (appProperties.isNotEmpty()) metadata.put("appProperties", JSONObject(appProperties))
        val body = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(metadata.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
            .addPart(content.toRequestBody(mimeType.toMediaType()))
            .build()
        val url = "$UPLOAD_API/files".toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", FILE_FIELDS)
            .build()
        return parseFile(send(Request.Builder().url(url).post(body).build()))
    }

    /** A file this app created earlier with the given app property, or null. Skips trashed files. */
    fun findByAppProperty(key: String, value: String): DriveFile? {
        val url = "$API/files".toHttpUrl().newBuilder()
            .addQueryParameter(
                "q",
                "appProperties has { key='${escape(key)}' and value='${escape(value)}' } and trashed = false",
            )
            .addQueryParameter("pageSize", "1")
            .addQueryParameter("fields", "files($FILE_FIELDS)")
            .build()
        val files = getJson(url).optJSONArray("files") ?: return null
        return if (files.length() == 0) null else parseFile(files.getJSONObject(0))
    }

    private fun getJson(url: HttpUrl): JSONObject = send(Request.Builder().url(url).build())

    private fun send(request: Request): JSONObject {
        http.newCall(request).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) throw DriveException(response.code, errorMessage(body))
            return try {
                JSONObject(body)
            } catch (e: JSONException) {
                throw IOException("Drive sent an unreadable answer", e)
            }
        }
    }

    /** A folder to read, and the album (top subfolder) it belongs to; none for the main folder. */
    private class Folder(val id: String, val albumId: String?, val albumName: String?)

    private fun parsePhoto(file: JSONObject, folder: Folder): DrivePhoto {
        val modified = file.stringOrNull("modifiedTime")
        val image = file.optJSONObject("imageMediaMetadata")
        val sideways = image?.optInt("rotation", 0)?.let { it % 2 == 1 } ?: false
        val width = image?.optInt("width", 0)?.takeIf { it > 0 }
        val height = image?.optInt("height", 0)?.takeIf { it > 0 }
        return DrivePhoto(
            id = file.getString("id"),
            name = file.getString("name"),
            mimeType = file.getString("mimeType"),
            version = file.stringOrNull("md5Checksum") ?: modified ?: "0",
            albumName = folder.albumName,
            albumFolderId = folder.albumId,
            takenAtMillis = parseExifTime(image?.stringOrNull("time")),
            createdAtMillis = file.stringOrNull("createdTime")?.let { Instant.parse(it).toEpochMilli() } ?: 0L,
            ownerName = file.optJSONArray("owners")?.optJSONObject(0)?.stringOrNull("displayName"),
            thumbnailLink = file.stringOrNull("thumbnailLink"),
            // Drive's rotation counts quarter turns.
            width = if (sideways) height else width,
            height = if (sideways) width else height,
        )
    }

    private fun parseFile(file: JSONObject) = DriveFile(
        id = file.getString("id"),
        name = file.getString("name"),
        mimeType = file.getString("mimeType"),
        canAddChildren = file.optJSONObject("capabilities")?.optBoolean("canAddChildren"),
        parents = file.optJSONArray("parents")?.let { arr -> List(arr.length()) { arr.getString(it) } }.orEmpty(),
    )

    companion object {
        private const val API = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD_API = "https://www.googleapis.com/upload/drive/v3"
        private const val FILE_FIELDS = "id,name,mimeType,parents,capabilities(canAddChildren)"
        const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private const val LIST_FIELDS = "nextPageToken,files(id,name,mimeType,md5Checksum,createdTime," +
            "modifiedTime,thumbnailLink,imageMediaMetadata(time,width,height,rotation),owners(displayName))"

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

        /** Quotes a value for a Drive search query. */
        private fun escape(value: String) = value.replace("\\", "\\\\").replace("'", "\\'")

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

/** A Drive file or folder. [canAddChildren] is null when Drive did not say. */
data class DriveFile(
    val id: String,
    val name: String,
    val mimeType: String,
    val canAddChildren: Boolean?,
    /** Folders that hold the file, when we may see them. */
    val parents: List<String> = emptyList(),
) {
    val isFolder: Boolean get() = mimeType == DriveClient.FOLDER_MIME
}

/** Drive answered with an error status, for example 403 when the folder is not shared with us. */
class DriveException(val code: Int, message: String) : IOException("Drive error $code: $message")
