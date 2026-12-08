package com.familytv.phone.upload

import android.util.Log
import com.familytv.shared.FirestoreNames
import com.familytv.shared.FirestoreNames.Photo
import com.familytv.shared.FirestoreNames.Thumb
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.firestore
import kotlinx.coroutines.tasks.await
import java.io.File
import java.util.Date

/**
 * Writes photos/{driveFileId}, the record that makes the TV show a new photo within seconds, and
 * thumbs/{driveFileId}, its thumbnail for the phones, in one write.
 */
object PhotoRecords {

    /**
     * Returns when Firestore has stored the record. Writing the same photo again replaces its record.
     * If the chosen album was deleted meanwhile, the photo goes in without an album.
     */
    suspend fun write(driveFileId: String, uploaderUid: String, item: QueueItem, ready: ReadyPhoto, thumb: File) {
        try {
            write(driveFileId, uploaderUid, item, ready, thumb, item.albumId)
        } catch (e: FirebaseFirestoreException) {
            if (e.code != FirebaseFirestoreException.Code.PERMISSION_DENIED || item.albumId == null) throw e
            Log.i("FamilyTvUpload", "Album ${item.albumId} refused (deleted?): sending without an album")
            write(driveFileId, uploaderUid, item, ready, thumb, albumId = null)
        }
    }

    private suspend fun write(
        driveFileId: String,
        uploaderUid: String,
        item: QueueItem,
        ready: ReadyPhoto,
        thumb: File,
        albumId: String?,
    ) {
        val record = mapOf(
            Photo.ALBUM_ID to albumId,
            Photo.UPLOADER_UID to uploaderUid,
            Photo.TAKEN_AT to ready.takenAtMillis?.let { Timestamp(Date(it)) },
            Photo.UPLOADED_AT to FieldValue.serverTimestamp(),
            Photo.UPDATED_AT to FieldValue.serverTimestamp(),
            Photo.WIDTH to ready.width,
            Photo.HEIGHT to ready.height,
            Photo.HIDDEN to false,
            Photo.SOURCE to Photo.SOURCE_SHARE,
            Photo.SOURCE_HASH to item.sourceHash,
        )
        val db = Firebase.firestore
        db.batch()
            .set(db.collection(FirestoreNames.PHOTOS).document(driveFileId), record)
            .set(db.collection(FirestoreNames.THUMBS).document(driveFileId), mapOf(Thumb.THUMB to Blob.fromBytes(thumb.readBytes())))
            .commit().await()
    }
}
