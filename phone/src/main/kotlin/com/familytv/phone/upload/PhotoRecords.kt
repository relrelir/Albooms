package com.familytv.phone.upload

import com.familytv.shared.FirestoreNames
import com.familytv.shared.FirestoreNames.Photo
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.firestore
import kotlinx.coroutines.tasks.await
import java.io.File
import java.util.Date

/** Writes photos/{driveFileId}: the record that makes the TV show a new photo within seconds. */
object PhotoRecords {

    /** Returns when Firestore has stored the record. Writing the same photo again replaces its record. */
    suspend fun write(driveFileId: String, uploaderUid: String, item: QueueItem, ready: ReadyPhoto, thumb: File) {
        val record = mapOf(
            Photo.ALBUM_ID to null,
            Photo.UPLOADER_UID to uploaderUid,
            Photo.TAKEN_AT to ready.takenAtMillis?.let { Timestamp(Date(it)) },
            Photo.UPLOADED_AT to FieldValue.serverTimestamp(),
            Photo.UPDATED_AT to FieldValue.serverTimestamp(),
            Photo.WIDTH to ready.width,
            Photo.HEIGHT to ready.height,
            Photo.HIDDEN to false,
            Photo.SOURCE to Photo.SOURCE_SHARE,
            Photo.SOURCE_HASH to item.sourceHash,
            Photo.THUMB to Blob.fromBytes(thumb.readBytes()),
        )
        Firebase.firestore.collection(FirestoreNames.PHOTOS).document(driveFileId).set(record).await()
    }
}
