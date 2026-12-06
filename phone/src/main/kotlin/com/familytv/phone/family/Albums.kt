package com.familytv.phone.family

import com.familytv.shared.FirestoreNames
import com.familytv.shared.FirestoreNames.Album
import com.familytv.shared.FirestoreNames.Photo
import com.google.android.gms.tasks.Task
import com.google.firebase.Firebase
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.firestore
import kotlinx.coroutines.tasks.await

/** The family's albums: labels on photos (photos.albumId). Only the admin makes and renames them. */
object Albums {

    data class Info(val id: String, val name: String)

    private val db get() = Firebase.firestore

    /** By name. */
    suspend fun list(): List<Info> = db.collection(FirestoreNames.ALBUMS).get().await().documents
        .map { Info(it.id, it.getString(Album.NAME).orEmpty()) }
        .sortedBy { it.name }

    suspend fun create(name: String, adminUid: String): Info {
        val ref = db.collection(FirestoreNames.ALBUMS).document()
        val clean = name.trim().take(Album.MAX_NAME)
        ref.set(mapOf(Album.NAME to clean, Album.COVER_PHOTO_ID to null, Album.CREATED_BY to adminUid)).await()
        return Info(ref.id, clean)
    }

    suspend fun rename(id: String, name: String) {
        db.collection(FirestoreNames.ALBUMS).document(id).update(Album.NAME, name.trim().take(Album.MAX_NAME)).await()
    }

    /** Puts a photo in another album (null: no album). Any family member may. */
    fun movePhoto(photoId: String, albumId: String?): Task<Void> =
        db.collection(FirestoreNames.PHOTOS).document(photoId).update(
            mapOf(Photo.ALBUM_ID to albumId, Photo.UPDATED_AT to FieldValue.serverTimestamp()),
        )
}
