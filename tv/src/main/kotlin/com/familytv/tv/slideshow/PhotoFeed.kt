package com.familytv.tv.slideshow

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.familytv.shared.FirestoreNames
import com.familytv.shared.PairingLink
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.firestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import java.security.SecureRandom
import kotlin.coroutines.resume

/**
 * The TV's link to the family in Firestore.
 *
 * The TV signs in anonymously; its user ID is its tvId. Until the admin pairs it (tvs/{tvId}
 * exists) it offers a one-time code, shown on screen as a QR ([pairing]). Once paired it hears
 * about photos the phones send: it listens for photo records changed after the last one seen,
 * so only new records are read, never the whole collection.
 */
class PhotoFeed(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("photo-feed", Context.MODE_PRIVATE)
    private val auth = Firebase.auth
    private val db = Firebase.firestore
    private val random = SecureRandom()

    private val _pairing = MutableStateFlow<PairingLink?>(null)
    /** While the TV is not paired: what its QR holds. Null once paired (or before Firestore answers). */
    val pairing: StateFlow<PairingLink?> = _pairing.asStateFlow()

    /** Runs until cancelled. Calls [onNewPhotos] on the main thread with the Drive file IDs of new photos. */
    suspend fun run(onNewPhotos: (List<String>) -> Unit) {
        while (true) {
            try {
                val user = auth.currentUser ?: checkNotNull(auth.signInAnonymously().await().user)
                Log.i(TAG, "TV id: ${user.uid}")
                pairedChanges(user.uid).collectLatest { paired ->
                    if (paired) {
                        _pairing.value = null
                        Log.i(TAG, "Paired with the family")
                        listenForPhotos(onNewPhotos)
                    } else {
                        Log.i(TAG, "Not paired: showing a pairing code")
                        offerPairing(user.uid)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Photo feed stopped", e)
                _pairing.value = null
            }
            delay(RETRY_MILLIS)
        }
    }

    /**
     * True while tvs/{tvId} exists. "Not paired" is trusted only from the server, not from the
     * local cache, so a paired TV does not flash its QR while starting offline.
     * MetadataChanges.INCLUDE: when the server confirms what the cache already said, only the
     * metadata changes, and without it that confirmation never arrives.
     */
    private fun pairedChanges(tvId: String): Flow<Boolean> = callbackFlow {
        val registration = db.collection(FirestoreNames.TVS).document(tvId)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                when {
                    error != null -> close(error)
                    snapshot == null -> Unit
                    snapshot.exists() -> trySend(true)
                    !snapshot.metadata.isFromCache -> trySend(false)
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

    private suspend fun listenForPhotos(onNewPhotos: (List<String>) -> Unit): Nothing {
        while (true) {
            val error = listen(onNewPhotos)
            Log.w(TAG, "Photo records listener stopped: ${error.code}", error)
            delay(RETRY_MILLIS)
        }
    }

    /** Listens until Firestore reports an error, and returns it. */
    private suspend fun listen(onNewPhotos: (List<String>) -> Unit): FirebaseFirestoreException =
        suspendCancellableCoroutine { cont ->
            val since = lastSeen()
            Log.i(TAG, "Listening for photos after $since")
            val registration = db.collection(FirestoreNames.PHOTOS)
                .whereGreaterThan(FirestoreNames.Photo.UPDATED_AT, since)
                .orderBy(FirestoreNames.Photo.UPDATED_AT, Query.Direction.ASCENDING)
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        if (cont.isActive) cont.resume(error)
                        return@addSnapshotListener
                    }
                    val changes = snapshot?.documentChanges.orEmpty()
                        .filter { it.type != DocumentChange.Type.REMOVED }
                    if (changes.isEmpty()) return@addSnapshotListener
                    changes.mapNotNull { it.document.getTimestamp(FirestoreNames.Photo.UPDATED_AT) }
                        .maxOrNull()
                        ?.let(::saveLastSeen)
                    val ids = changes.map { it.document.id }
                    Log.i(TAG, "New photo records: $ids")
                    onNewPhotos(ids)
                }
            // After an error Firestore stops the listener by itself.
            cont.invokeOnCancellation { registration.remove() }
        }

    /**
     * The newest record already handled. The first time, "now": photos sent before the
     * TV was set up are already in the Drive folder, which the TV reads anyway.
     */
    private fun lastSeen(): Timestamp {
        if (!prefs.contains(KEY_SECONDS)) saveLastSeen(Timestamp.now())
        return Timestamp(prefs.getLong(KEY_SECONDS, 0), prefs.getInt(KEY_NANOS, 0))
    }

    private fun saveLastSeen(time: Timestamp) {
        prefs.edit {
            putLong(KEY_SECONDS, time.seconds)
            putInt(KEY_NANOS, time.nanoseconds)
        }
    }

    private companion object {
        const val TAG = "FamilyTvFeed"
        const val KEY_SECONDS = "last_seen_seconds"
        const val KEY_NANOS = "last_seen_nanos"
        const val RETRY_MILLIS = 30_000L
        const val CODE_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    }
}
