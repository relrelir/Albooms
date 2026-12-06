package com.familytv.tv.slideshow

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.familytv.shared.FirestoreNames
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.firestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlin.coroutines.resume

/**
 * Hears about photos the phones send: listens to Firestore for photo records changed after
 * the last one seen, so only new records are read, never the whole collection.
 *
 * The TV signs in anonymously. Firestore lets it read only once it is paired
 * (tvs/{its uid} exists); until then it tries again every few minutes.
 */
class PhotoFeed(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("photo-feed", Context.MODE_PRIVATE)
    private val auth = Firebase.auth
    private val db = Firebase.firestore

    /** Runs until cancelled. Calls [onNewPhotos] on the main thread with the Drive file IDs of new photos. */
    suspend fun run(onNewPhotos: (List<String>) -> Unit) {
        while (true) {
            val wait = try {
                val user = auth.currentUser ?: checkNotNull(auth.signInAnonymously().await().user)
                // Pairing needs this ID (by hand until the QR pairing of stage 5).
                Log.i(TAG, "TV id: ${user.uid}")
                val error = listen(onNewPhotos)
                Log.w(TAG, "Photo feed stopped: ${error.code}", error)
                if (error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) NOT_PAIRED_RETRY_MILLIS else RETRY_MILLIS
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Photo feed could not start", e)
                RETRY_MILLIS
            }
            delay(wait)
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
        const val NOT_PAIRED_RETRY_MILLIS = 2 * 60_000L
    }
}
