package com.familytv.phone.family

import com.familytv.shared.FamilyTv
import com.familytv.shared.FirestoreNames
import com.familytv.shared.FirestoreNames.Command
import com.familytv.shared.FirestoreNames.Photo
import com.familytv.shared.FirestoreNames.State
import com.google.android.gms.tasks.Task
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.firestore
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import java.util.Date

/**
 * The phone as a remote control (SPEC.md, "שלט רחוק"): which TVs the family has, what one shows
 * now, commands to it, and hiding photos from the TVs.
 */
object TvRemote {

    data class Tv(val id: String, val name: String)

    /** tvs/{tvId}/state/current as the TV last wrote it. [albumId] null: all photos. */
    data class Shown(
        val photoId: String?,
        val playing: Boolean,
        val updatedAtMillis: Long?,
        val albumId: String?,
        val intervalSec: Int,
        val order: String,
    )

    /** The parts of photos/{id} the phone shows. [uploaderUid] is null for a file added to Drive without the app. */
    class PhotoInfo(val id: String, val thumb: ByteArray?, val uploaderUid: String?, val hidden: Boolean)

    private val db get() = Firebase.firestore
    private val memberNames = HashMap<String, String?>()

    suspend fun tvs(): List<Tv> = db.collection(FirestoreNames.TVS).get().await().documents
        .map { Tv(it.id, it.getString(FirestoreNames.Tv.NAME).orEmpty()) }
        .sortedBy { it.name }

    /** Asks the TV to report every photo it shows until [untilMillis] (phone clock). */
    fun setViewer(tvId: String, untilMillis: Long): Task<Void> =
        db.collection(FirestoreNames.TVS).document(tvId)
            .update(FirestoreNames.Tv.VIEWER_UNTIL, Timestamp(Date(untilMillis)))

    /** What [tvId] shows, each time it reports. Null while it never reported. */
    fun shownChanges(tvId: String): Flow<Shown?> = callbackFlow {
        val registration = db.collection(FirestoreNames.TVS).document(tvId)
            .collection(FirestoreNames.STATE).document(FirestoreNames.STATE_CURRENT)
            .addSnapshotListener { snapshot, error ->
                when {
                    error != null -> close(error)
                    snapshot == null -> Unit
                    !snapshot.exists() -> trySend(null)
                    else -> trySend(
                        Shown(
                            photoId = snapshot.getString(State.CURRENT_PHOTO_ID),
                            playing = snapshot.getBoolean(State.PLAYING) != false,
                            updatedAtMillis = snapshot.getTimestamp(State.UPDATED_AT)?.toDate()?.time,
                            albumId = snapshot.getString(State.ALBUM_ID),
                            intervalSec = snapshot.getLong(State.INTERVAL_SEC)?.toInt() ?: FamilyTv.DEFAULT_INTERVAL_SEC,
                            order = snapshot.getString(State.ORDER) ?: State.ORDER_RANDOM,
                        ),
                    )
                }
            }
        awaitClose { registration.remove() }
    }

    /** Null when the photo has no record yet (a file just added to Drive without the app). */
    suspend fun photo(id: String): PhotoInfo? {
        val doc = db.collection(FirestoreNames.PHOTOS).document(id).get().await()
        return if (doc.exists()) doc.toPhotoInfo() else null
    }

    /** The family member's name, read once per run. */
    suspend fun memberName(uid: String): String? {
        if (uid in memberNames) return memberNames[uid]
        val name = db.collection(FirestoreNames.MEMBERS).document(uid).get().await()
            .getString(FirestoreNames.Member.NAME)
        memberNames[uid] = name
        return name
    }

    /** A remote-control button: one of [Command]'s types. The TV carries it out and deletes it. */
    fun send(tvId: String, type: String, uid: String, payload: Map<String, Any?>? = null): Task<*> =
        db.collection(FirestoreNames.TVS).document(tvId).collection(FirestoreNames.COMMANDS).add(
            mapOf(
                Command.TYPE to type,
                Command.PAYLOAD to payload,
                Command.CREATED_BY to uid,
                Command.CREATED_AT to FieldValue.serverTimestamp(),
            ),
        )

    /** Hides the photo from every TV, or brings it back. The file stays in Drive. */
    fun setHidden(photoId: String, hidden: Boolean): Task<Void> =
        db.collection(FirestoreNames.PHOTOS).document(photoId).update(
            mapOf(Photo.HIDDEN to hidden, Photo.UPDATED_AT to FieldValue.serverTimestamp()),
        )

    suspend fun hiddenPhotos(): List<PhotoInfo> = db.collection(FirestoreNames.PHOTOS)
        .whereEqualTo(Photo.HIDDEN, true)
        .limit(MAX_HIDDEN_LISTED)
        .get().await().documents
        .map { it.toPhotoInfo() }

    private fun DocumentSnapshot.toPhotoInfo() = PhotoInfo(
        id = id,
        thumb = getBlob(Photo.THUMB)?.toBytes(),
        uploaderUid = getString(Photo.UPLOADER_UID),
        hidden = getBoolean(Photo.HIDDEN) == true,
    )

    private const val MAX_HIDDEN_LISTED = 200L
}
