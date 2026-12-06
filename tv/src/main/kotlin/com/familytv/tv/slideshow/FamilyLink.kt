package com.familytv.tv.slideshow

import android.content.Context
import android.util.Log
import com.familytv.shared.FamilyTv
import com.familytv.shared.FirestoreNames
import com.familytv.shared.FirestoreNames.Command
import com.familytv.shared.FirestoreNames.Photo
import com.familytv.shared.FirestoreNames.State
import com.familytv.shared.PairingLink
import com.familytv.shared.drive.DriveClient
import com.familytv.shared.drive.DrivePhoto
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.auth
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.firestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.security.SecureRandom
import java.util.Date
import kotlin.coroutines.resume

/**
 * The TV's link to the family in Firestore.
 *
 * The TV signs in anonymously; its user ID is its tvId. Until the admin pairs it (tvs/{tvId}
 * exists) it offers a one-time code, shown on screen as a QR ([pairing]). Once paired it:
 * - listens for photo records changed after the last one seen (the whole collection only once, on
 *   the first run), to show a photo sent from a phone at once and to skip hidden photos ([hidden]);
 * - carries out the commands the phones send (next, previous, pause, play), and deletes them;
 * - reports what it shows in tvs/{tvId}/state/current: on every photo while a phone has
 *   "עכשיו בטלוויזיה" open (tvs/{tvId}.viewerUntil is in the future), otherwise only when it
 *   pauses or resumes, to save writes;
 * - adds records, with thumbnails, for photos put in the Drive folder without the app.
 *
 * All callbacks and calls happen on the main thread.
 */
class FamilyLink(context: Context) {
    private val auth = Firebase.auth
    private val db = Firebase.firestore
    private val random = SecureRandom()
    private val records = RecordStore(context.applicationContext)
    private val addingRecords = Mutex()

    private val _pairing = MutableStateFlow<PairingLink?>(null)
    /** While the TV is not paired: what its QR holds. Null once paired (or before Firestore answers). */
    val pairing: StateFlow<PairingLink?> = _pairing.asStateFlow()

    private val _hidden = MutableStateFlow(records.hiddenIds())
    /** Drive file IDs of photos hidden from the TV. Known from the last run before Firestore answers. */
    val hidden: StateFlow<Set<String>> = _hidden.asStateFlow()

    /** This TV's ID once paired; before that Firestore refuses its writes. */
    private var pairedTvId: String? = null
    private var viewerUntilMillis: Long? = null
    private var shownPhotoId: String? = null
    /** Null until the slideshow reports for the first time. */
    private var playing: Boolean? = null
    /** Photos already announced as new ("id@updatedAt"), so a repeated snapshot does not jump again. */
    private val announced = HashSet<String>()

    interface Events {
        /** Photos just sent from a phone, newest last. */
        fun onNewPhotos(ids: List<String>)

        /** A command from a phone, one of [Command]'s types. */
        fun onCommand(type: String)

        /** The TV is up to date with the photo records: a good time for [addDriveRecords]. */
        fun onRecordsReady()
    }

    /** Runs until cancelled (while the slideshow is on screen). */
    suspend fun run(events: Events) {
        try {
            runLoop(events)
        } finally {
            pairedTvId = null
            _pairing.value = null
        }
    }

    private suspend fun runLoop(events: Events): Nothing {
        while (true) {
            try {
                val user = auth.currentUser ?: checkNotNull(auth.signInAnonymously().await().user)
                Log.i(TAG, "TV id: ${user.uid}")
                tvChanges(user.uid)
                    .onEach { onTvRecord(it) }
                    .map { it != null }
                    .distinctUntilChanged()
                    .collectLatest { paired ->
                        if (paired) {
                            _pairing.value = null
                            pairedTvId = user.uid
                            Log.i(TAG, "Paired with the family")
                            writeState()
                            coroutineScope {
                                launch { keepListening("Photo records") { listenForRecords(events) } }
                                launch { keepListening("Commands") { listenForCommands(user.uid, events) } }
                            }
                        } else {
                            pairedTvId = null
                            Log.i(TAG, "Not paired: showing a pairing code")
                            offerPairing(user.uid)
                        }
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Family link stopped", e)
                _pairing.value = null
                pairedTvId = null
            }
            delay(RETRY_MILLIS)
        }
    }

    /** The slideshow now shows [photoId], playing or paused. */
    fun reportShown(photoId: String, playing: Boolean) {
        val playingChanged = playing != this.playing
        val photoChanged = photoId != shownPhotoId
        shownPhotoId = photoId
        this.playing = playing
        if (playingChanged || (photoChanged && isWatched())) writeState()
    }

    /**
     * Adds a record, with a thumbnail, for each Drive photo that has none: files put in the folder
     * without the app (for example from a computer). Skips files added in the last minutes, since a
     * phone may still be writing their record. At most [MAX_NEW_RECORDS] per call.
     */
    suspend fun addDriveRecords(photos: List<DrivePhoto>, drive: DriveClient) {
        if (pairedTvId == null || !records.caughtUp) return
        if (!addingRecords.tryLock()) return
        try {
            val cutoff = System.currentTimeMillis() - RECORD_GRACE_MILLIS
            val missing = photos
                .filter { !records.knows(it.id) && it.createdAtMillis in 1..cutoff }
                .take(MAX_NEW_RECORDS)
            if (missing.isEmpty()) return
            Log.i(TAG, "Adding records for ${missing.size} photos found in Drive")
            val done = mutableListOf<String>()
            for (photo in missing) {
                val thumb = withContext(Dispatchers.IO) { thumbnail(photo, drive) } ?: continue
                try {
                    withTimeout(WRITE_TIMEOUT_MILLIS) {
                        db.collection(FirestoreNames.PHOTOS).document(photo.id).set(driveRecord(photo, thumb)).await()
                    }
                    done += photo.id
                } catch (e: TimeoutCancellationException) {
                    Log.w(TAG, "Firestore is slow; adding the other records next time")
                    break
                } catch (e: FirebaseFirestoreException) {
                    Log.w(TAG, "Record for ${photo.id} refused: ${e.code}")
                    // A phone wrote it meanwhile, or Firestore will never take it: do not try again.
                    if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) done += photo.id
                }
            }
            records.addKnown(done)
            Log.i(TAG, "Added ${done.size} records")
        } finally {
            addingRecords.unlock()
        }
    }

    private fun isWatched(): Boolean = viewerUntilMillis?.let { it > System.currentTimeMillis() } == true

    /**
     * A phone that opens "עכשיו בטלוויזיה" (or keeps it open) moves viewerUntil later: it gets
     * the state at once, even when the TV is paused or another phone was already watching.
     */
    private fun onTvRecord(record: TvRecord?) {
        val before = viewerUntilMillis
        viewerUntilMillis = record?.viewerUntilMillis
        val extended = viewerUntilMillis?.let { before == null || it > before } == true
        if (extended && isWatched()) {
            Log.i(TAG, "A phone is showing what is on the TV")
            writeState()
        }
    }

    private fun writeState() {
        val tvId = pairedTvId ?: return
        val photoId = shownPhotoId ?: return
        db.collection(FirestoreNames.TVS).document(tvId)
            .collection(FirestoreNames.STATE).document(FirestoreNames.STATE_CURRENT)
            .set(
                mapOf(
                    State.CURRENT_PHOTO_ID to photoId,
                    State.ALBUM_ID to null,
                    State.PLAYING to (playing ?: true),
                    State.INTERVAL_SEC to FamilyTv.DEFAULT_INTERVAL_SEC,
                    State.ORDER to State.ORDER_RANDOM,
                    State.UPDATED_AT to FieldValue.serverTimestamp(),
                ),
            )
            .addOnFailureListener { Log.w(TAG, "Could not report what is on the TV", it) }
    }

    /**
     * tvs/{tvId}: null while it does not exist (not paired). "Not paired" is trusted only from the
     * server, not from the local cache, so a paired TV does not flash its QR while starting offline.
     * MetadataChanges.INCLUDE: when the server confirms what the cache already said, only the
     * metadata changes, and without it that confirmation never arrives.
     */
    private fun tvChanges(tvId: String): Flow<TvRecord?> = callbackFlow {
        val registration = db.collection(FirestoreNames.TVS).document(tvId)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                when {
                    error != null -> close(error)
                    snapshot == null -> Unit
                    snapshot.exists() -> trySend(
                        TvRecord(snapshot.getTimestamp(FirestoreNames.Tv.VIEWER_UNTIL)?.toDate()?.time),
                    )
                    !snapshot.metadata.isFromCache -> trySend(null)
                }
            }
        awaitClose { registration.remove() }
    }.distinctUntilChanged()

    /** Writes a new code every [PairingLink.CODE_REFRESH_MINUTES] minutes, until cancelled by the pairing. */
    private suspend fun offerPairing(tvId: String): Nothing {
        while (true) {
            val link = PairingLink(tvId, newCode())
            db.collection(FirestoreNames.PAIRING).document(tvId).set(
                mapOf(
                    FirestoreNames.Pairing.CODE to link.code,
                    FirestoreNames.Pairing.CREATED_AT to FieldValue.serverTimestamp(),
                ),
            ).await()
            _pairing.value = link
            delay(PairingLink.CODE_REFRESH_MINUTES * 60_000)
        }
    }

    private fun newCode(): String = buildString {
        repeat(PairingLink.CODE_LENGTH) { append(CODE_CHARS[random.nextInt(CODE_CHARS.length)]) }
    }

    private suspend fun keepListening(what: String, listen: suspend () -> FirebaseFirestoreException): Nothing {
        while (true) {
            val error = listen()
            Log.w(TAG, "$what listener stopped: ${error.code}", error)
            delay(RETRY_MILLIS)
        }
    }

    /**
     * Listens for photo records changed after the newest one seen, until Firestore reports an
     * error, and returns it. On the first run that is every record: they fill [records], and none
     * of them counts as new.
     */
    private suspend fun listenForRecords(events: Events): FirebaseFirestoreException =
        suspendCancellableCoroutine { cont ->
            val since = records.lastSeen()
            var ready = false
            Log.i(TAG, if (records.caughtUp) "Listening for photo records after $since" else "Reading all photo records once")
            val registration = db.collection(FirestoreNames.PHOTOS)
                .whereGreaterThan(Photo.UPDATED_AT, since)
                .orderBy(Photo.UPDATED_AT, Query.Direction.ASCENDING)
                // Also the server's "nothing new" after a cached answer, which ends the first read.
                .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                    if (error != null) {
                        if (cont.isActive) cont.resume(error)
                        return@addSnapshotListener
                    }
                    if (snapshot == null) return@addSnapshotListener
                    val wasCaughtUp = records.caughtUp
                    val complete = !snapshot.metadata.isFromCache
                    val (removed, changed) = snapshot.documentChanges.partition { it.type == DocumentChange.Type.REMOVED }
                    if (removed.isNotEmpty() || changed.isNotEmpty() || (complete && !wasCaughtUp)) {
                        _hidden.value = records.apply(
                            changed.map {
                                RecordStore.Record(
                                    id = it.document.id,
                                    hidden = it.document.getBoolean(Photo.HIDDEN) == true,
                                    updatedAt = it.document.getTimestamp(Photo.UPDATED_AT),
                                )
                            },
                            removed.map { it.document.id },
                            complete,
                        )
                    }
                    if (!wasCaughtUp && complete) Log.i(TAG, "Read all photo records")
                    if (wasCaughtUp) {
                        val sent = changed.map { it.document }.filter(::isNewlySent).map { it.id }
                        if (sent.isNotEmpty()) {
                            Log.i(TAG, "New photos from a phone: $sent")
                            events.onNewPhotos(sent)
                        }
                    }
                    if (complete && !ready) {
                        ready = true
                        events.onRecordsReady()
                    }
                }
            // After an error Firestore stops the listener by itself.
            cont.invokeOnCancellation { registration.remove() }
        }

    /**
     * Sent from a phone just now: the phone sets uploadedAt and updatedAt to the same server time.
     * Hiding, restoring or moving a photo changes only updatedAt.
     */
    private fun isNewlySent(doc: DocumentSnapshot): Boolean {
        val updatedAt = doc.getTimestamp(Photo.UPDATED_AT) ?: return false
        return doc.getString(Photo.SOURCE) == Photo.SOURCE_SHARE &&
            doc.getBoolean(Photo.HIDDEN) != true &&
            doc.getTimestamp(Photo.UPLOADED_AT) == updatedAt &&
            announced.add("${doc.id}@${updatedAt.seconds}.${updatedAt.nanoseconds}")
    }

    /**
     * Carries out commands as they arrive and deletes them. Commands already waiting when the TV
     * starts listening are old (the TV was off or the app closed): deleted without being carried out.
     */
    private suspend fun listenForCommands(tvId: String, events: Events): FirebaseFirestoreException =
        suspendCancellableCoroutine { cont ->
            var live = false
            val registration = db.collection(FirestoreNames.TVS).document(tvId)
                .collection(FirestoreNames.COMMANDS)
                .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                    if (error != null) {
                        if (cont.isActive) cont.resume(error)
                        return@addSnapshotListener
                    }
                    if (snapshot == null) return@addSnapshotListener
                    val added = snapshot.documentChanges
                        .filter { it.type == DocumentChange.Type.ADDED }
                        .map { it.document }
                        .sortedBy { it.getTimestamp(Command.CREATED_AT) }
                    for (doc in added) {
                        val type = doc.getString(Command.TYPE).orEmpty()
                        if (live) {
                            Log.i(TAG, "Command from a phone: $type")
                            events.onCommand(type)
                        } else {
                            Log.i(TAG, "Dropping an old command: $type")
                        }
                        doc.reference.delete()
                    }
                    if (!snapshot.metadata.isFromCache) live = true
                }
            cont.invokeOnCancellation { registration.remove() }
        }

    /** Drive's own small copy of the photo, already upright. Null if Drive has none yet. */
    private fun thumbnail(photo: DrivePhoto, drive: DriveClient): ByteArray? {
        val url = DriveClient.resizedUrl(photo, THUMB_SIDE_PX) ?: return null
        return try {
            drive.download(url).takeIf { it.size <= MAX_THUMB_BYTES }
                ?: null.also { Log.w(TAG, "Thumbnail of ${photo.id} is too big") }
        } catch (e: IOException) {
            Log.w(TAG, "Could not get the thumbnail of ${photo.id}", e)
            null
        }
    }

    private fun driveRecord(photo: DrivePhoto, thumb: ByteArray): Map<String, Any?> = mapOf(
        Photo.ALBUM_ID to null,
        Photo.UPLOADER_UID to null,
        Photo.TAKEN_AT to photo.takenAtMillis?.let { Timestamp(Date(it)) },
        Photo.UPLOADED_AT to Timestamp(Date(photo.createdAtMillis)),
        Photo.UPDATED_AT to FieldValue.serverTimestamp(),
        Photo.WIDTH to (photo.width ?: 0),
        Photo.HEIGHT to (photo.height ?: 0),
        Photo.HIDDEN to false,
        Photo.SOURCE to Photo.SOURCE_DRIVE,
        Photo.SOURCE_HASH to photo.version.take(100),
        Photo.THUMB to Blob.fromBytes(thumb),
    )

    private data class TvRecord(val viewerUntilMillis: Long?)

    private companion object {
        const val TAG = "FamilyTvLink"
        const val RETRY_MILLIS = 30_000L
        const val CODE_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        /** A phone writes its record seconds after uploading; after this long a file without one came from elsewhere. */
        const val RECORD_GRACE_MILLIS = 10 * 60_000L
        const val MAX_NEW_RECORDS = 100
        const val WRITE_TIMEOUT_MILLIS = 20_000L
        const val THUMB_SIDE_PX = 320
        const val MAX_THUMB_BYTES = 100 * 1024
    }
}
