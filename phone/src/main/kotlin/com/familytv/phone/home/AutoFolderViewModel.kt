package com.familytv.phone.home

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.familytv.phone.PhoneSettings
import com.familytv.phone.R
import com.familytv.phone.autosend.AutoFolder
import com.familytv.phone.autosend.AutoSendWorker
import com.familytv.phone.family.Albums
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class AutoFolderState(
    /** The gallery album watched; null when "תיקייה אוטומטית" is off. */
    val folderName: String? = null,
    /** The family album its photos go into; null for none. */
    val albumId: String? = null,
    val albums: List<Albums.Info> = emptyList(),
    val hasPermission: Boolean = false,
    /** The permission was refused: Android may not ask again, so the app's settings are offered. */
    val permissionRefused: Boolean = false,
    /** The gallery's albums, while the list to choose from is open. */
    val buckets: List<AutoFolder.Bucket>? = null,
    /** The album tapped in the list, until "להתחיל" confirms it. */
    val confirming: AutoFolder.Bucket? = null,
    val busy: Boolean = false,
    val message: String? = null,
    /** Android does not hold back the sending when the app is closed ([AutoFolder.runsInBackground]). */
    val runsInBackground: Boolean = true,
    /** An album was just chosen: ask Android now to let the app run in the background. */
    val askBackground: Boolean = false,
)

/** The "תיקייה אוטומטית" card on the main screen. */
class AutoFolderViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = PhoneSettings(app)

    private val _state = MutableStateFlow(AutoFolderState())
    val state: StateFlow<AutoFolderState> = _state.asStateFlow()

    /**
     * When the main screen shows: what is set, and new photos are sent now (in case Android did not
     * wake the app since), and the watch is set up again if it was lost.
     */
    fun load() {
        refresh()
        if (settings.autoFolderId != null && AutoFolder.hasPermission(getApplication())) {
            AutoSendWorker.watch(getApplication())
            viewModelScope.launch { AutoFolder.sendNew(getApplication()) }
        }
        viewModelScope.launch { loadAlbums() }
    }

    /** The answer to the permission request. */
    fun onPermissionResult() {
        refresh()
        if (!AutoFolder.hasPermission(getApplication())) {
            _state.update { it.copy(message = text(R.string.auto_permission_needed), permissionRefused = true) }
        } else if (settings.autoFolderId == null) {
            openChooser()
        } else {
            viewModelScope.launch { AutoFolder.sendNew(getApplication()) }
            AutoSendWorker.watch(getApplication())
        }
    }

    fun openChooser() {
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            val buckets = AutoFolder.buckets(getApplication())
            _state.update {
                it.copy(
                    busy = false,
                    buckets = buckets.takeIf { list -> list.isNotEmpty() },
                    message = if (buckets.isEmpty()) text(R.string.auto_no_albums) else null,
                )
            }
        }
    }

    fun closeChooser() = _state.update { it.copy(buckets = null) }

    /** A tap in the list asks first: every new photo in that album will go to the TV. */
    fun pick(bucket: AutoFolder.Bucket) = _state.update { it.copy(buckets = null, confirming = bucket) }

    fun cancelPick() = _state.update { it.copy(confirming = null) }

    fun confirmPick() {
        val bucket = _state.value.confirming ?: return
        _state.update { it.copy(confirming = null, busy = true) }
        viewModelScope.launch {
            AutoFolder.choose(getApplication(), bucket, _state.value.albumId)
            refresh()
            _state.update {
                it.copy(busy = false, message = text(R.string.auto_started, bucket.name), askBackground = !it.runsInBackground)
            }
        }
    }

    fun backgroundAsked() = _state.update { it.copy(askBackground = false) }

    /** Back from Android's question (or its settings). */
    fun onBackgroundResult() = refresh()

    fun chooseAlbum(albumId: String?) {
        settings.autoAlbumId = albumId
        _state.update { it.copy(albumId = albumId) }
    }

    fun stop() {
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            AutoFolder.stop(getApplication())
            refresh()
            _state.update { it.copy(busy = false, message = text(R.string.auto_stopped)) }
        }
    }

    private fun refresh() {
        val allowed = AutoFolder.hasPermission(getApplication())
        _state.update {
            it.copy(
                folderName = settings.autoFolderId?.let { settings.autoFolderName.orEmpty() },
                albumId = settings.autoAlbumId,
                hasPermission = allowed,
                permissionRefused = it.permissionRefused && !allowed,
                message = if (allowed && it.permissionRefused) null else it.message,
                runsInBackground = AutoFolder.runsInBackground(getApplication()),
            )
        }
    }

    /** A family album that no longer exists is dropped: its photos would be refused. */
    private suspend fun loadAlbums() {
        val albums = try {
            withTimeoutOrNull(ALBUMS_TIMEOUT_MILLIS) { Albums.list() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "No albums: $e")
            null
        } ?: return
        val albumId = settings.autoAlbumId
        if (albumId != null && albums.none { it.id == albumId }) settings.autoAlbumId = null
        _state.update { it.copy(albums = albums, albumId = settings.autoAlbumId) }
    }

    private fun text(id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    private companion object {
        const val TAG = "FamilyTvAuto"
        const val ALBUMS_TIMEOUT_MILLIS = 5_000L
    }
}
