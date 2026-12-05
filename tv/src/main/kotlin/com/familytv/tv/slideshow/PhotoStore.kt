package com.familytv.tv.slideshow

import android.content.Context
import android.util.Log
import com.familytv.shared.drive.DrivePhoto
import java.io.File

/** Keeps the last photo list from Drive on disk, so the slideshow starts even without internet. */
class PhotoStore(context: Context) {
    private val file = File(context.filesDir, "photos.json")

    fun load(): List<DrivePhoto> = try {
        if (file.exists()) DrivePhoto.listFromJson(file.readText()) else emptyList()
    } catch (e: Exception) {
        Log.w("FamilyTv", "Could not read the saved photo list", e)
        emptyList()
    }

    fun save(photos: List<DrivePhoto>) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(DrivePhoto.listToJson(photos))
        tmp.renameTo(file)
    }
}
