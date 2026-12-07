package com.familytv.phone.upload

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import com.familytv.shared.FamilyTv
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.max

/** The photo cannot be turned into a JPEG (unknown format, or a broken file). */
class UnreadablePhotoException(message: String) : IOException(message)

/**
 * Prepares a photo for the TV: upright, at most [FamilyTv.MAX_UPLOAD_SIDE_PX] on the long side,
 * JPEG at [FamilyTv.UPLOAD_JPEG_QUALITY], with the original's EXIF (date, camera, location)
 * copied over. Also makes the small thumbnail for the shared gallery.
 */
object PhotoProcessor {

    private const val THUMB_SIDE_PX = 320
    private const val THUMB_QUALITY = 70

    /** Writes [ready] and [thumb] from [original]. [displayName] gives the name in Drive. */
    fun process(original: File, ready: File, thumb: File, displayName: String): ReadyPhoto {
        val exif = runCatching { ExifInterface(original) }.getOrNull()
        val orientation = exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            ?: ExifInterface.ORIENTATION_NORMAL
        val takenAt = exif?.let(::takenAtMillis)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(original.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw UnreadablePhotoException("Unknown image format (${bounds.outMimeType})")
        }
        val maxSide = FamilyTv.MAX_UPLOAD_SIDE_PX
        val upright = orientation == ExifInterface.ORIENTATION_NORMAL ||
            orientation == ExifInterface.ORIENTATION_UNDEFINED

        // Already a small, upright JPEG (typical for WhatsApp): send it as it is, nothing to lose.
        val photo: Bitmap
        val width: Int
        val height: Int
        if (bounds.outMimeType == "image/jpeg" && upright && max(bounds.outWidth, bounds.outHeight) <= maxSide) {
            original.copyTo(ready, overwrite = true)
            width = bounds.outWidth
            height = bounds.outHeight
            photo = decodeSampled(original, THUMB_SIDE_PX * 2)
        } else {
            val decoded = decodeSampled(original, maxSide)
            val scale = minOf(1f, maxSide.toFloat() / max(decoded.width, decoded.height))
            val matrix = orientationMatrix(orientation).apply { preScale(scale, scale) }
            photo = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            if (photo !== decoded) decoded.recycle()
            ready.outputStream().use { photo.compress(Bitmap.CompressFormat.JPEG, FamilyTv.UPLOAD_JPEG_QUALITY, it) }
            width = photo.width
            height = photo.height
            if (exif != null) copyExif(exif, ready, width, height)
        }

        // Both paths leave [photo] upright, so the thumbnail needs no turning.
        writeThumb(photo, thumb)
        photo.recycle()

        return ReadyPhoto(
            uploadName = jpegName(displayName),
            width = width,
            height = height,
            takenAtMillis = takenAt,
        )
    }

    /** Decodes at the smallest power-of-two step that still keeps the long side at least [minSide]. */
    private fun decodeSampled(file: File, minSide: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= minSide) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw UnreadablePhotoException("Cannot decode the image")
    }

    private fun writeThumb(photo: Bitmap, thumb: File) {
        val scale = minOf(1f, THUMB_SIDE_PX.toFloat() / max(photo.width, photo.height))
        val matrix = Matrix().apply { setScale(scale, scale) }
        val small = Bitmap.createBitmap(photo, 0, 0, photo.width, photo.height, matrix, true)
        thumb.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, THUMB_QUALITY, it) }
        if (small !== photo) small.recycle()
    }

    /** Turns pixels the way EXIF orientation says, so the photo needs no orientation tag. */
    private fun orientationMatrix(orientation: Int) = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> { setRotate(180f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
        }
    }

    /** Copies date, camera and location from the original; the pixels are now upright. */
    private fun copyExif(source: ExifInterface, target: File, width: Int, height: Int) {
        val out = ExifInterface(target)
        for (tag in COPIED_TAGS) source.getAttribute(tag)?.let { out.setAttribute(tag, it) }
        out.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
        out.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, width.toString())
        out.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, height.toString())
        out.saveAttributes()
    }

    /**
     * When the photo was taken: EXIF's original time (or digitized time), in the time zone it
     * recorded, otherwise the phone's. Null when the photo has neither (WhatsApp, screenshots).
     */
    private fun takenAtMillis(exif: ExifInterface): Long? {
        val tags = listOf(
            ExifInterface.TAG_DATETIME_ORIGINAL to ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
            ExifInterface.TAG_DATETIME_DIGITIZED to ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        )
        for ((timeTag, offsetTag) in tags) {
            val text = exif.getAttribute(timeTag)?.trim() ?: continue
            val local = runCatching { LocalDateTime.parse(text, EXIF_TIME) }.getOrNull() ?: continue
            val offset = exif.getAttribute(offsetTag)?.let { runCatching { ZoneOffset.of(it.trim()) }.getOrNull() }
            val instant = if (offset != null) local.toInstant(offset) else local.atZone(ZoneId.systemDefault()).toInstant()
            return instant.toEpochMilli()
        }
        return null
    }

    private val EXIF_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

    private fun jpegName(displayName: String): String {
        val base = displayName.substringBeforeLast('.', displayName).ifBlank { "photo" }
        return "$base.jpg"
    }

    private val COPIED_TAGS = listOf(
        // When
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME,
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME,
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
        // Where
        ExifInterface.TAG_GPS_VERSION_ID,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_GPS_PROCESSING_METHOD,
        ExifInterface.TAG_GPS_IMG_DIRECTION,
        ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
        // Camera
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_LENS_MAKE,
        ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
        ExifInterface.TAG_METERING_MODE,
        // Words
        ExifInterface.TAG_IMAGE_DESCRIPTION,
        ExifInterface.TAG_USER_COMMENT,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_IMAGE_UNIQUE_ID,
    )
}
