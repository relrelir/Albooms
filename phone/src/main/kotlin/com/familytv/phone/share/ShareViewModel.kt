package com.familytv.phone.share

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.Log
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.familytv.phone.PhoneSettings
import com.familytv.phone.R
import com.familytv.phone.drive.DriveAccess
import com.familytv.phone.family.Albums
import com.familytv.phone.family.FamilyAccount
import com.familytv.phone.upload.ImportResult
import com.familytv.phone.upload.PhotoImporter
import com.familytv.phone.upload.UploadQueue
import com.familytv.phone.upload.UploadWorker
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface SharePhase {
    data object Ready : SharePhase
    data class Working(val done: Int, val total: Int) : SharePhase
    data class Done(val added: Int, val duplicates: Int, val failed: List<String>) : SharePhase
    data class Problem(val message: String) : SharePhase
}

data class ShareState(
    val photoCount: Int = 0,
    val previews: List<ImageBitmap> = emptyList(),
    val phase: SharePhase = SharePhase.Ready,
    /** Google's account and consent screen, to open now. */
    val signInScreen: PendingIntent? = null,
    /** The family's albums, once read; empty when there are none (or no connection). */
    val albums: List<Albums.Info> = emptyList(),
    /** The album to send into; null for none. */
    val albumId: String? = null,
)

/** The share screen: copies the shared photos into the upload queue and starts sending. */
class ShareViewModel(app: Application) : AndroidViewModel(app) {

    private val settings = PhoneSettings(app)
    private val access = DriveAccess(app)
    private val account = FamilyAccount(app)
    private val queue = UploadQueue(app)
    private val importer = PhotoImporter(app, queue)

    private var uris: List<Uri> = emptyList()

    private val _state = MutableStateFlow(ShareState())
    val state: StateFlow<ShareState> = _state.asStateFlow()

    /** Called once with the photos from the sharing app. */
    fun setPhotos(shared: List<Uri>) {
        if (uris.isNotEmpty()) return
        uris = shared
        _state.update { it.copy(photoCount = shared.size) }
        viewModelScope.launch(Dispatchers.IO) {
            val previews = shared.take(MAX_PREVIEWS).mapNotNull { loadPreview(it) }
            _state.update { it.copy(previews = previews) }
        }
        loadAlbums()
    }

    fun chooseAlbum(albumId: String?) = _state.update { it.copy(albumId = albumId) }

    /** The album choice, starting from the last album used. Without a connection: no albums, no wait. */
    private fun loadAlbums() {
        if (account.user == null || settings.isMember != true) return
        viewModelScope.launch {
            val albums = try {
                withTimeoutOrNull(ALBUMS_TIMEOUT_MILLIS) { Albums.list() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "No albums: $e")
                null
            } ?: return@launch
            val last = settings.lastAlbumId?.takeIf { id -> albums.any { it.id == id } }
            _state.update { it.copy(albums = albums, albumId = it.albumId ?: last) }
        }
    }

    /**
     * "Send": make sure the user is signed in with Google and Drive access is approved
     * (the first time this shows Google's screens over [activity]), then queue the photos.
     */
    fun send(activity: Activity) {
        if (_state.value.phase is SharePhase.Working || uris.isEmpty()) return
        _state.update { it.copy(phase = SharePhase.Working(0, uris.size)) }
        viewModelScope.launch {
            try {
                val user = account.user ?: account.signInWithGoogle(activity)
                val result = access.requestToken(user.email)
                if (result.hasResolution()) {
                    _state.update { it.copy(signInScreen = result.pendingIntent) }
                } else {
                    driveApproved()
                }
            } catch (e: GetCredentialCancellationException) {
                _state.update { it.copy(phase = SharePhase.Problem(text(R.string.share_sign_in_needed))) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    fun onSignInScreenOpened() = _state.update { it.copy(signInScreen = null) }

    fun onSignInResult(resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK && data == null) {
            _state.update { it.copy(phase = SharePhase.Problem(text(R.string.share_sign_in_needed))) }
            return
        }
        viewModelScope.launch {
            try {
                access.resultFromIntent(data)
                driveApproved()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    /**
     * Someone not in the family list cannot send. Without network the answer waits:
     * the photos are queued, and the upload checks again.
     */
    private suspend fun driveApproved() {
        settings.signedIn = true
        if (settings.isMember != true) {
            val member = try {
                account.refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "Could not check membership now: $e")
                null
            }
            if (member == false) {
                _state.update { it.copy(phase = SharePhase.Problem(text(R.string.share_not_member))) }
                return
            }
        }
        importAll()
    }

    private suspend fun importAll() {
        val albumId = _state.value.albumId
        settings.lastAlbumId = albumId
        var added = 0
        var duplicates = 0
        val failed = mutableListOf<String>()
        withContext(Dispatchers.IO) {
            queue.cleanIncoming()
            uris.forEachIndexed { index, uri ->
                _state.update { it.copy(phase = SharePhase.Working(index, uris.size)) }
                when (val result = importer.import(uri, albumId)) {
                    is ImportResult.Added -> added++
                    is ImportResult.Duplicate -> duplicates++
                    is ImportResult.Failed -> failed += result.name
                }
            }
        }
        Log.i(TAG, "Shared ${uris.size}: added $added, already sent $duplicates, failed ${failed.size}")
        if (added > 0) UploadWorker.start(getApplication())
        _state.update { it.copy(phase = SharePhase.Done(added, duplicates, failed)) }
    }

    private fun fail(e: Exception) {
        Log.w(TAG, "Share failed", e)
        val message = when {
            e is ApiException && e.statusCode == CommonStatusCodes.NETWORK_ERROR -> text(R.string.share_no_network)
            e is ApiException -> text(R.string.share_google_error, e.statusCode, e.message.orEmpty())
            else -> e.message ?: e.toString()
        }
        _state.update { it.copy(phase = SharePhase.Problem(message)) }
    }

    private fun loadPreview(uri: Uri): ImageBitmap? = runCatching {
        val resolver = getApplication<Application>().contentResolver
        val bitmap: Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            resolver.loadThumbnail(uri, Size(PREVIEW_PX, PREVIEW_PX), null)
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= PREVIEW_PX) sample *= 2
            resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            }
        }
        bitmap?.asImageBitmap()
    }.onFailure { Log.i(TAG, "No preview for $uri: $it") }.getOrNull()

    private fun text(id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    private companion object {
        const val TAG = "FamilyTvShare"
        const val MAX_PREVIEWS = 8
        const val PREVIEW_PX = 240
        const val ALBUMS_TIMEOUT_MILLIS = 5_000L
    }
}
