package com.familytv.phone.home

import android.app.Application
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.familytv.phone.PhoneSettings
import com.familytv.phone.R
import com.familytv.phone.family.Albums
import com.familytv.phone.family.TvRemote
import com.familytv.phone.gallery.ThumbCache
import com.familytv.shared.FamilyTv
import com.familytv.shared.FirestoreNames.Command
import com.familytv.shared.FirestoreNames.State
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout

/** The photo a TV shows now. */
data class NowShowing(
    val photoId: String,
    /** Null when the photo has no record yet (just added to Drive without the app). */
    val thumb: ImageBitmap?,
    /** The family member who sent it. */
    val from: String?,
    /** Added to Drive without the app (for example from a computer). */
    val fromDrive: Boolean,
    /** Only a photo with a record can be hidden. */
    val hasRecord: Boolean,
)

data class HiddenPhoto(val id: String, val thumb: ImageBitmap?)

data class RemoteState(
    val loading: Boolean = true,
    val tvs: List<TvRemote.Tv> = emptyList(),
    val tvId: String? = null,
    val now: NowShowing? = null,
    val playing: Boolean = true,
    /** How the TV plays, as it last reported: album (null: all photos), seconds per photo, order. */
    val albumId: String? = null,
    val intervalSec: Int = FamilyTv.DEFAULT_INTERVAL_SEC,
    val order: String = State.ORDER_RANDOM,
    val albums: List<Albums.Info> = emptyList(),
    /** Whether the TV answered since the screen opened; null while waiting. */
    val answering: Boolean? = null,
    /** The hidden photos, while their list is open. */
    val hiddenList: List<HiddenPhoto>? = null,
    val message: String? = null,
)

/**
 * "עכשיו בטלוויזיה": while the screen is open, the TV reports every photo it shows
 * (tvs/{tvId}.viewerUntil), and the buttons send it commands.
 */
class RemoteViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = PhoneSettings(app)

    private val _state = MutableStateFlow(RemoteState())
    val state: StateFlow<RemoteState> = _state.asStateFlow()

    private var session: Job? = null
    /** The TV told that this phone is watching it, to tell it when the phone stops. */
    private var watchedTvId: String? = null

    /** The screen shows: find the family's TVs and follow the chosen one. */
    fun start() {
        if (session?.isActive == true) return
        session = viewModelScope.launch {
            val tvs = try {
                TvRemote.tvs()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not read the TVs", e)
                _state.update { it.copy(loading = false, message = text(R.string.remote_failed, e.message ?: e.toString())) }
                return@launch
            }
            val tvId = tvs.firstOrNull { it.id == settings.tvId }?.id ?: tvs.firstOrNull()?.id
            _state.update { it.copy(loading = false, tvs = tvs, tvId = tvId) }
            if (tvId != null) {
                launch { loadAlbums() }
                follow(tvId)
            }
        }
    }

    /** The screen is hidden: the TV goes back to reporting only pauses. */
    fun stop() {
        session?.cancel()
        session = null
        stopWatching()
    }

    fun selectTv(tvId: String) {
        if (tvId == _state.value.tvId) return
        settings.tvId = tvId
        session?.cancel()
        stopWatching()
        _state.update { it.copy(tvId = tvId, now = null, answering = null, message = null) }
        session = viewModelScope.launch { follow(tvId) }
    }

    fun next() = send(Command.NEXT)

    fun previous() = send(Command.PREV)

    fun togglePlay() = send(if (_state.value.playing) Command.PAUSE else Command.PLAY)

    /** Which album the TV shows; null for all photos. */
    fun chooseAlbum(albumId: String?) = send(Command.SET_ALBUM, mapOf(Command.PAYLOAD_ALBUM_ID to albumId))

    fun setInterval(seconds: Int) = send(Command.SET_INTERVAL, mapOf(Command.PAYLOAD_INTERVAL_SEC to seconds))

    fun setOrder(order: String) = send(Command.SET_ORDER, mapOf(Command.PAYLOAD_ORDER to order))

    private suspend fun loadAlbums() {
        try {
            val albums = Albums.list()
            _state.update { it.copy(albums = albums) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the albums", e)
        }
    }

    /** Hides the photo on screen from every TV; the TV moves on at once. The file stays in Drive. */
    fun hideCurrent() {
        val now = _state.value.now?.takeIf { it.hasRecord } ?: return
        _state.update { it.copy(message = null) }
        viewModelScope.launch {
            val error = attempt { TvRemote.setHidden(now.photoId, true).await() }
            _state.update { it.copy(message = error ?: text(R.string.remote_hidden_done)) }
        }
    }

    fun openHidden() {
        _state.update { it.copy(message = null) }
        viewModelScope.launch {
            try {
                val photos = coroutineScope {
                    TvRemote.hiddenPhotos().map { async { HiddenPhoto(it.id, thumbOf(it.id)) } }.awaitAll()
                }
                _state.update { it.copy(hiddenList = photos) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not read the hidden photos", e)
                _state.update { it.copy(message = text(R.string.remote_failed, e.message ?: e.toString())) }
            }
        }
    }

    fun closeHidden() = _state.update { it.copy(hiddenList = null) }

    fun restore(photoId: String) {
        viewModelScope.launch {
            val error = attempt { TvRemote.setHidden(photoId, false).await() }
            _state.update {
                if (error != null) {
                    it.copy(message = error)
                } else {
                    it.copy(
                        hiddenList = it.hiddenList?.filterNot { photo -> photo.id == photoId },
                        message = text(R.string.remote_restored),
                    )
                }
            }
        }
    }

    /** Keeps the TV reporting while the screen is open, and shows what it reports. */
    private suspend fun follow(tvId: String) {
        try {
            coroutineScope {
                val since = System.currentTimeMillis()
                watchedTvId = tvId
                _state.update { it.copy(answering = null) }
                launch {
                    while (true) {
                        TvRemote.setViewer(tvId, System.currentTimeMillis() + VIEWER_MILLIS)
                            .addOnFailureListener { Log.w(TAG, "Could not tell the TV that a phone is watching", it) }
                        delay(VIEWER_REFRESH_MILLIS)
                    }
                }
                launch {
                    delay(ANSWER_TIMEOUT_MILLIS)
                    _state.update { if (it.answering == null) it.copy(answering = false) else it }
                }
                TvRemote.shownChanges(tvId).collectLatest { shown -> onShown(shown, since) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Stopped following the TV", e)
            _state.update { it.copy(message = text(R.string.remote_failed, e.message ?: e.toString())) }
        }
    }

    private suspend fun onShown(shown: TvRemote.Shown?, since: Long) {
        if (shown == null) return
        // The TV reports at once when a phone starts watching; an older report means it is off.
        val fresh = shown.updatedAtMillis?.let { it >= since - CLOCK_SLACK_MILLIS } == true
        _state.update {
            it.copy(
                playing = shown.playing,
                albumId = shown.albumId,
                intervalSec = shown.intervalSec,
                order = shown.order,
                answering = if (fresh) true else it.answering,
            )
        }
        val photoId = shown.photoId ?: return
        if (photoId == _state.value.now?.photoId) return
        val now = try {
            val info = TvRemote.photo(photoId)
            NowShowing(
                photoId = photoId,
                thumb = if (info != null) thumbOf(photoId) else null,
                from = info?.uploaderUid?.let { TvRemote.memberName(it) },
                fromDrive = info != null && info.uploaderUid == null,
                hasRecord = info != null,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not read photo $photoId", e)
            NowShowing(photoId, thumb = null, from = null, fromDrive = false, hasRecord = false)
        }
        _state.update { it.copy(now = now) }
    }

    private fun send(type: String, payload: Map<String, Any?>? = null) {
        val tvId = _state.value.tvId ?: return
        val uid = Firebase.auth.currentUser?.uid ?: return
        _state.update { it.copy(message = null) }
        viewModelScope.launch {
            val error = attempt { TvRemote.send(tvId, type, uid, payload).await() }
            if (error != null) _state.update { it.copy(message = error) }
        }
    }

    private fun stopWatching() {
        val tvId = watchedTvId ?: return
        watchedTvId = null
        TvRemote.setViewer(tvId, System.currentTimeMillis())
            .addOnFailureListener { Log.w(TAG, "Could not tell the TV that the phone stopped watching", it) }
    }

    /** Runs a Firestore write; returns what to tell the user if it did not go through. */
    private suspend fun attempt(write: suspend () -> Unit): String? = try {
        withTimeout(WRITE_TIMEOUT_MILLIS) { write() }
        null
    } catch (e: TimeoutCancellationException) {
        text(R.string.remote_offline)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Remote-control write failed", e)
        text(R.string.remote_failed, e.message ?: e.toString())
    }

    private suspend fun thumbOf(photoId: String): ImageBitmap? =
        ThumbCache.load(photoId, ThumbCache.file(getApplication(), photoId))?.asImageBitmap()

    private fun text(id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    override fun onCleared() = stopWatching()

    private companion object {
        const val TAG = "FamilyTvRemote"
        /** The TV reports every photo until then; refreshed while the screen stays open. */
        const val VIEWER_MILLIS = 10 * 60_000L
        const val VIEWER_REFRESH_MILLIS = 5 * 60_000L
        const val ANSWER_TIMEOUT_MILLIS = 15_000L
        /** The phone's clock and Firestore's may differ a little. */
        const val CLOCK_SLACK_MILLIS = 60_000L
        const val WRITE_TIMEOUT_MILLIS = 10_000L
    }
}
