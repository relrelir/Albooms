package com.familytv.phone.gallery

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.familytv.phone.PhoneSettings
import com.familytv.phone.R
import com.familytv.phone.family.Albums
import com.familytv.phone.family.Family
import com.familytv.phone.family.TvRemote
import com.familytv.shared.FirestoreNames.Command
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout

data class GalleryState(
    /** Reading what changed since last time. The photos already on the phone show meanwhile. */
    val loading: Boolean = true,
    /** Every photo not hidden, newest first. */
    val photos: List<CatalogPhoto> = emptyList(),
    val albums: List<Albums.Info> = emptyList(),
    /** Family members' names by uid. */
    val names: Map<String, String> = emptyMap(),
    /** null: every album; [GalleryViewModel.NONE]: photos without an album; else an album ID. */
    val albumFilter: String? = null,
    /** null: everyone; [GalleryViewModel.NONE]: added to Drive without the app; else a uid. */
    val senderFilter: String? = null,
    val selectedId: String? = null,
    val tvs: List<TvRemote.Tv> = emptyList(),
    val tvId: String? = null,
    val isAdmin: Boolean = false,
    /** The admin's album list (new album, rename) is open. */
    val managingAlbums: Boolean = false,
    val message: String? = null,
) {
    val shown: List<CatalogPhoto>
        get() = photos.filter { photo ->
            (albumFilter == null || (photo.albumId ?: GalleryViewModel.NONE) == albumFilter) &&
                (senderFilter == null || (photo.uploaderUid ?: GalleryViewModel.NONE) == senderFilter)
        }

    val selected: CatalogPhoto? get() = selectedId?.let { id -> photos.firstOrNull { it.id == id } }

    /** The senders that have photos, by name; the Drive "sender" when some photo came from there. */
    val senders: List<String>
        get() = photos.map { it.uploaderUid ?: GalleryViewModel.NONE }.distinct()
            .sortedWith(compareBy({ it == GalleryViewModel.NONE }, { names[it] ?: "" }))
}

/**
 * "הגלריה המשותפת": every family photo, by album and by sender. Tapping one shows it on the TV now,
 * moves it to another album or hides it. The admin also makes and renames albums.
 */
class GalleryViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = PhoneSettings(app)
    private val catalog = PhotoCatalog(app)

    private val _state = MutableStateFlow(GalleryState(isAdmin = settings.isAdmin))
    val state: StateFlow<GalleryState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            show(catalog.all())
            coroutineScope {
                launch { readAlbums() }
                launch { readNames() }
                launch { readTvs() }
                try {
                    if (catalog.refresh() > 0) ThumbCache.forgetMissing()
                    show(catalog.all())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not read the photo records", e)
                    _state.update { it.copy(message = text(R.string.gallery_offline)) }
                }
            }
            _state.update { it.copy(loading = false) }
        }
    }

    fun filterAlbum(albumId: String?) = _state.update { it.copy(albumFilter = albumId) }

    fun filterSender(uid: String?) = _state.update { it.copy(senderFilter = uid) }

    fun select(photoId: String?) = _state.update { it.copy(selectedId = photoId) }

    fun selectTv(tvId: String) {
        settings.tvId = tvId
        _state.update { it.copy(tvId = tvId) }
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    /** The TV shows this photo now, and goes on from it. */
    fun showNow(photoId: String) {
        val tvId = _state.value.tvId ?: return
        val uid = Firebase.auth.currentUser?.uid ?: return
        viewModelScope.launch {
            val outcome = attempt {
                TvRemote.send(tvId, Command.SHOW_PHOTO, uid, mapOf(Command.PAYLOAD_PHOTO_ID to photoId)).await()
            }
            _state.update {
                it.copy(
                    selectedId = if (outcome is Outcome.Failed) it.selectedId else null,
                    message = outcome.message ?: text(R.string.gallery_show_now_done),
                )
            }
        }
    }

    /** Null: no album. */
    fun move(photoId: String, albumId: String?) {
        viewModelScope.launch {
            val outcome = attempt { Albums.movePhoto(photoId, albumId).await() }
            if (outcome !is Outcome.Failed) {
                catalog.update(photoId) { it.copy(albumId = albumId) }
                show(catalog.all())
            }
            _state.update { it.copy(message = outcome.message ?: text(R.string.gallery_moved)) }
        }
    }

    /** Hidden from every TV; it can come back from "תמונות מוסתרות" on the main screen. */
    fun hide(photoId: String) {
        viewModelScope.launch {
            val outcome = attempt { TvRemote.setHidden(photoId, true).await() }
            if (outcome !is Outcome.Failed) {
                catalog.update(photoId) { it.copy(hidden = true) }
                show(catalog.all())
            }
            _state.update {
                it.copy(
                    selectedId = if (outcome is Outcome.Failed) it.selectedId else null,
                    message = outcome.message ?: text(R.string.gallery_hidden_done),
                )
            }
        }
    }

    fun openAlbums() = _state.update { it.copy(managingAlbums = true) }

    fun closeAlbums() = _state.update { it.copy(managingAlbums = false) }

    /** Admin only. */
    fun createAlbum(name: String) {
        val uid = Firebase.auth.currentUser?.uid ?: return
        if (name.isBlank()) return
        viewModelScope.launch {
            var created: Albums.Info? = null
            val outcome = attempt { created = Albums.create(name, uid) }
            if (outcome is Outcome.Done) readAlbums()
            _state.update {
                it.copy(message = outcome.message ?: text(R.string.gallery_album_created, created?.name ?: name.trim()))
            }
        }
    }

    /** Admin only. */
    fun renameAlbum(albumId: String, name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val outcome = attempt { Albums.rename(albumId, name) }
            if (outcome is Outcome.Done) readAlbums()
            _state.update { it.copy(message = outcome.message ?: text(R.string.gallery_album_renamed)) }
        }
    }

    private fun show(all: List<CatalogPhoto>) {
        val photos = all.filterNot { it.hidden }.sortedByDescending { it.dateMillis }
        _state.update { state ->
            state.copy(
                photos = photos,
                selectedId = state.selectedId?.takeIf { id -> photos.any { it.id == id } },
            )
        }
    }

    private suspend fun readAlbums() {
        try {
            val albums = Albums.list()
            _state.update { it.copy(albums = albums) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the albums", e)
        }
    }

    private suspend fun readNames() {
        try {
            val names = Family.members().associate { it.uid to it.name }
            _state.update { it.copy(names = names) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the family names", e)
        }
    }

    private suspend fun readTvs() {
        try {
            val tvs = TvRemote.tvs()
            val tvId = tvs.firstOrNull { it.id == settings.tvId }?.id ?: tvs.firstOrNull()?.id
            _state.update { it.copy(tvs = tvs, tvId = tvId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the TVs", e)
        }
    }

    private sealed interface Outcome {
        /** What to tell the user instead of the success text; null when it went through. */
        val message: String?

        object Done : Outcome {
            override val message: String? = null
        }

        /** No answer yet (no connection): Firestore sends it when the connection returns. */
        class Queued(override val message: String) : Outcome

        class Failed(override val message: String) : Outcome
    }

    /** Runs a Firestore write. */
    private suspend fun attempt(write: suspend () -> Unit): Outcome = try {
        withTimeout(WRITE_TIMEOUT_MILLIS) { write() }
        Outcome.Done
    } catch (e: TimeoutCancellationException) {
        Outcome.Queued(text(R.string.remote_offline))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Gallery write failed", e)
        Outcome.Failed(text(R.string.remote_failed, e.message ?: e.toString()))
    }

    private fun text(id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    companion object {
        /** In the filters: no album, or no sender (added to Drive without the app). */
        const val NONE = ""
        private const val TAG = "FamilyTvGallery"
        private const val WRITE_TIMEOUT_MILLIS = 10_000L
    }
}
