package com.familytv.tv.slideshow

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil3.SingletonImageLoader
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Scale
import coil3.toBitmap
import com.familytv.shared.FamilyTv
import com.familytv.shared.FirestoreNames.Command
import com.familytv.shared.PairingLink
import com.familytv.shared.drive.DriveClient
import com.familytv.shared.drive.DrivePhoto
import com.familytv.tv.BuildConfig
import com.familytv.tv.TvApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.min

sealed interface Status {
    data object Loading : Status
    /** The build has no Drive key or folder ID. */
    data object NotConfigured : Status
    /** The folder has no photos. */
    data object Empty : Status
    /** Nothing to show: Drive is unreachable and no photo is cached. */
    data class NoConnection(val detail: String?) : Status
    data object Ready : Status
}

data class Slide(val photo: DrivePhoto, val image: ImageBitmap)

data class SlideshowState(
    val status: Status = Status.Loading,
    val slide: Slide? = null,
    /** 1-based place of the current photo in the playlist. */
    val position: Int = 0,
    val total: Int = 0,
    val paused: Boolean = false,
    val offline: Boolean = false,
    /** Not paired with the family yet: the QR to show. */
    val pairing: PairingLink? = null,
    /** The pairing screen was put aside with OK; it comes back the next time the app opens. */
    val pairingDismissed: Boolean = false,
)

/**
 * Runs the slideshow: keeps the playlist in step with Drive, loads each photo at screen size
 * (from the cache when possible), and moves on every [FamilyTv.DEFAULT_INTERVAL_SEC] seconds.
 * Through Firestore ([FamilyLink]): a photo sent from a phone is shown at once, hidden photos
 * are skipped, and the phones' remote-control commands are carried out.
 * All playlist changes happen on the main thread.
 */
class SlideshowViewModel(application: Application) : AndroidViewModel(application), FamilyLink.Events {
    private val app = application as TvApp
    private val imageLoader = SingletonImageLoader.get(application)
    private val store = PhotoStore(application)
    private val link = FamilyLink(application)
    private val connectivity = application.getSystemService(ConnectivityManager::class.java)

    private val _state = MutableStateFlow(SlideshowState())
    val state: StateFlow<SlideshowState> = _state.asStateFlow()

    /** Every photo in the Drive folder, as last read. */
    private var drivePhotos: List<DrivePhoto> = emptyList()
    /** [drivePhotos] came from Drive in this run, not from the list saved by an older version. */
    private var driveListFresh = false
    /** Hidden from the TV (Drive file IDs). */
    private var hidden: Set<String> = link.hidden.value
    /** Play order: [drivePhotos] without [hidden]. Shuffled once; new photos go right after the current one. */
    private val playlist = mutableListOf<DrivePhoto>()
    private var currentId: String? = null
    private var playJob: Job? = null
    /** Firestore: new photos, hidden photos, commands. Runs only while the slideshow is on screen. */
    private var linkJob: Job? = null
    private var visible = false
    private var lastError: String? = null
    private var lastSyncOkAt = 0L
    private val syncRequests = Channel<Unit>(Channel.CONFLATED)
    private val intervalMillis = FamilyTv.DEFAULT_INTERVAL_SEC * 1000L

    private val screenWidth: Int
    private val screenHeight: Int

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            viewModelScope.launch {
                _state.update { it.copy(offline = false) }
                syncRequests.trySend(Unit)
            }
        }

        override fun onLost(network: Network) {
            viewModelScope.launch { _state.update { it.copy(offline = !isOnlineNow()) } }
        }
    }
    private var networkCallbackRegistered = false

    init {
        val metrics = application.resources.displayMetrics
        screenWidth = max(metrics.widthPixels, metrics.heightPixels)
        screenHeight = min(metrics.widthPixels, metrics.heightPixels)

        if (!app.isConfigured) {
            _state.value = SlideshowState(status = Status.NotConfigured)
        } else {
            _state.update { it.copy(offline = !isOnlineNow()) }
            connectivity.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true

            viewModelScope.launch {
                val saved = withContext(Dispatchers.IO) { store.load() }
                if (saved.isNotEmpty()) {
                    drivePhotos = saved
                    mergePlaylist()
                }
                for (request in syncRequests) sync()
            }
            viewModelScope.launch {
                while (true) {
                    syncRequests.trySend(Unit)
                    delay(FamilyTv.DRIVE_SYNC_INTERVAL_MIN * 60_000L)
                }
            }
            viewModelScope.launch {
                link.pairing.collect { pairing -> _state.update { it.copy(pairing = pairing) } }
            }
            viewModelScope.launch {
                link.hidden.collect { ids ->
                    if (ids == hidden) return@collect
                    Log.i(TAG, "Hidden photos: ${ids.size}")
                    hidden = ids
                    if (drivePhotos.isNotEmpty()) mergePlaylist()
                }
            }
        }
    }

    /**
     * The slideshow is on screen: play, and listen to the phones. Off screen (Home, another app)
     * neither, so the phones do not control or see a slideshow nobody sees.
     */
    fun onScreenStarted() {
        visible = true
        if (!app.isConfigured) return
        if (linkJob?.isActive != true) linkJob = viewModelScope.launch { link.run(this@SlideshowViewModel) }
        if (playJob?.isActive != true && !_state.value.paused && playlist.isNotEmpty()) {
            val shown = currentIndex()
            if (shown >= 0) startPlayer(shown, direction = 1, waitFirst = true) else startPlayer(0, direction = 1)
        }
    }

    fun onScreenStopped() {
        visible = false
        linkJob?.cancel()
        linkJob = null
        playJob?.cancel()
    }

    /** Remote OK on the pairing screen: watch the slideshow meanwhile. */
    fun dismissPairing() {
        Log.i(TAG, "Remote: pairing screen put aside")
        _state.update { it.copy(pairingDismissed = true) }
    }

    /**
     * A phone sent photos: read the folder now and show the newest of them at once.
     * Drive may list a new file a moment after the record arrives, so this tries a few times.
     */
    override fun onNewPhotos(ids: List<String>) {
        viewModelScope.launch {
            repeat(NEW_PHOTO_TRIES) { attempt ->
                if (attempt > 0) delay(NEW_PHOTO_RETRY_MILLIS)
                sync(force = true)
                val newest = ids.lastOrNull { id -> playlist.any { it.id == id } }
                if (newest != null) {
                    showNow(newest)
                    return@launch
                }
            }
            Log.w(TAG, "New photos $ids are not in the Drive folder")
        }
    }

    /** Adds records for photos put in Drive without the app, now that the TV knows which have one. */
    override fun onRecordsReady() {
        if (driveListFresh) viewModelScope.launch { link.addDriveRecords(drivePhotos, app.drive) }
    }

    /** A phone pressed a remote-control button. */
    override fun onCommand(type: String) {
        when (type) {
            Command.NEXT -> next()
            Command.PREV -> previous()
            Command.PAUSE -> if (!_state.value.paused) togglePause()
            Command.PLAY -> if (_state.value.paused) togglePause()
            else -> Log.i(TAG, "Command $type is not supported yet")
        }
    }

    /** Jumps to [photoId], unless paused: then it simply comes next. */
    private fun showNow(photoId: String) {
        val index = playlist.indexOfFirst { it.id == photoId }
        if (index < 0 || _state.value.paused) return
        Log.i(TAG, "New photo from a phone: showing it now")
        startPlayer(index, direction = 1)
    }

    /** Remote: next photo. */
    fun next() {
        Log.i(TAG, "Remote: next (from ${currentIndex() + 1})")
        if (playlist.isNotEmpty()) startPlayer(currentIndex() + 1, direction = 1)
    }

    /** Remote: previous photo. */
    fun previous() {
        Log.i(TAG, "Remote: previous (from ${currentIndex() + 1})")
        if (playlist.isNotEmpty()) startPlayer(currentIndex() - 1, direction = -1)
    }

    /** Remote OK: pause and show the photo's details, or resume. */
    fun togglePause() {
        Log.i(TAG, "Remote: ${if (_state.value.paused) "resume" else "pause"} at ${currentIndex() + 1}")
        if (_state.value.slide == null) return
        if (_state.value.paused) {
            _state.update { it.copy(paused = false) }
            startPlayer(currentIndex() + 1, direction = 1, waitFirst = true)
        } else {
            playJob?.cancel()
            _state.update { it.copy(paused = true) }
        }
        currentId?.let { link.reportShown(it, playing = !_state.value.paused) }
    }

    private suspend fun sync(force: Boolean = false) {
        // Startup and "network is back" often fire together; one successful sync covers them all.
        val sinceLastSync = SystemClock.elapsedRealtime() - lastSyncOkAt
        if (!force && lastSyncOkAt != 0L && lastError == null && sinceLastSync < MIN_SYNC_GAP_MILLIS) return

        val result = withContext(Dispatchers.IO) {
            runCatching { app.drive.listPhotos(BuildConfig.DRIVE_FOLDER_ID) }
        }
        result.onSuccess { photos ->
            Log.i(TAG, "Drive sync: ${photos.size} photos")
            lastError = null
            lastSyncOkAt = SystemClock.elapsedRealtime()
            withContext(Dispatchers.IO) { store.save(photos) }
            drivePhotos = photos
            driveListFresh = true
            mergePlaylist()
            viewModelScope.launch { link.addDriveRecords(photos, app.drive) }
        }.onFailure { e ->
            if (e is CancellationException) throw e
            Log.w(TAG, "Drive sync failed", e)
            lastError = e.message ?: e.javaClass.simpleName
            if (playlist.isEmpty()) _state.update { it.copy(status = Status.NoConnection(lastError)) }
        }
    }

    /** Rebuilds [playlist] from [drivePhotos] without the [hidden] ones. */
    private fun mergePlaylist() {
        val fresh = drivePhotos.filter { it.id !in hidden }.associateBy { it.id }
        val oldIndex = currentIndex()
        // The photo on screen was hidden or deleted: it leaves the screen at once.
        val currentGone = currentId != null && currentId !in fresh
        // Keep the current order, with fresh details (new resized-copy links); drop the rest.
        val kept = playlist.mapNotNull { fresh[it.id] }
        val keptIds = kept.mapTo(HashSet()) { it.id }
        val added = fresh.values.filter { it.id !in keptIds }.shuffled()
        // Right after the current photo, or where it was.
        val insertAt = when {
            oldIndex < 0 -> 0
            currentGone -> playlist.subList(0, oldIndex).count { it.id in fresh }
            else -> kept.indexOfFirst { it.id == currentId } + 1
        }

        playlist.clear()
        playlist.addAll(kept)
        playlist.addAll(insertAt, added)

        if (playlist.isEmpty()) {
            playJob?.cancel()
            currentId = null
            _state.update { it.copy(status = Status.Empty, slide = null, position = 0, total = 0) }
            return
        }
        _state.update { it.copy(position = currentIndex() + 1, total = playlist.size) }
        if (visible && (currentGone || (playJob?.isActive != true && !_state.value.paused))) {
            if (currentGone) Log.i(TAG, "The photo on screen was hidden or deleted: moving on")
            startPlayer(insertAt.coerceAtMost(playlist.lastIndex), direction = 1)
        }
    }

    private fun startPlayer(fromIndex: Int, direction: Int, waitFirst: Boolean = false) {
        playJob?.cancel()
        playJob = viewModelScope.launch {
            if (waitFirst) delay(intervalMillis)
            var index = if (waitFirst) currentIndex() + 1 else fromIndex
            var step = direction
            while (true) {
                val shown = showFirstLoadable(index, step)
                if (shown == null) {
                    if (_state.value.slide == null) {
                        _state.update { it.copy(status = Status.NoConnection(lastError)) }
                    }
                    delay(RETRY_MILLIS)
                    index = currentIndex() + 1
                    step = 1
                    continue
                }
                if (_state.value.paused) return@launch
                delay(intervalMillis)
                index = currentIndex() + 1
                step = 1
            }
        }
    }

    /** Shows the first photo, from [start] onwards in [direction], that loads. Returns its index. */
    private suspend fun showFirstLoadable(start: Int, direction: Int): Int? {
        val count = playlist.size
        for (attempt in 0 until count) {
            if (playlist.isEmpty()) return null
            val photo = playlist[Math.floorMod(start + attempt * direction, playlist.size)]
            // Offline, only cached photos can be shown.
            if (_state.value.offline && !isCached(photo)) continue
            val image = loadImage(photo) ?: continue
            currentId = photo.id
            val index = currentIndex()
            Log.i(TAG, "Showing ${index + 1}/${playlist.size}: ${photo.name}")
            _state.update {
                it.copy(
                    status = Status.Ready,
                    slide = Slide(photo, image),
                    position = index + 1,
                    total = playlist.size,
                )
            }
            if (index >= 0) prefetch(playlist[(index + 1) % playlist.size])
            link.reportShown(photo.id, playing = !_state.value.paused)
            return index
        }
        return null
    }

    /** Loads [photo] at screen size: Drive's resized copy first, the original file if that fails. */
    private suspend fun loadImage(photo: DrivePhoto): ImageBitmap? {
        val original = app.drive.mediaUrl(photo.id)
        for (url in listOfNotNull(DriveClient.resizedUrl(photo, screenWidth), original)) {
            when (val result = imageLoader.execute(request(photo, url))) {
                is SuccessResult -> return result.image.toBitmap().asImageBitmap()
                is ErrorResult -> {
                    lastError = result.throwable.message
                    Log.w(TAG, "Could not load ${photo.name} (${if (url == original) "original" else "resized"})", result.throwable)
                }
            }
        }
        return null
    }

    /** Downloads the next photo in the background, so the switch is instant. */
    private fun prefetch(photo: DrivePhoto) {
        val url = DriveClient.resizedUrl(photo, screenWidth) ?: app.drive.mediaUrl(photo.id)
        imageLoader.enqueue(request(photo, url))
    }

    /**
     * The cache key is the file and its content, not the URL: a cached photo is found
     * even after its resized-copy link has expired.
     */
    private fun request(photo: DrivePhoto, url: String) = ImageRequest.Builder(app)
        .data(url)
        .diskCacheKey(photo.cacheKey)
        .memoryCacheKey(photo.cacheKey)
        .size(screenWidth, screenHeight)
        .scale(Scale.FIT)
        .build()

    private suspend fun isCached(photo: DrivePhoto): Boolean = withContext(Dispatchers.IO) {
        imageLoader.diskCache?.openSnapshot(photo.cacheKey)?.use { true } ?: false
    }

    private fun currentIndex(): Int = playlist.indexOfFirst { it.id == currentId }

    private fun isOnlineNow(): Boolean {
        val network = connectivity.activeNetwork ?: return false
        return connectivity.getNetworkCapabilities(network)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    override fun onCleared() {
        if (networkCallbackRegistered) connectivity.unregisterNetworkCallback(networkCallback)
    }

    private companion object {
        const val TAG = "FamilyTv"
        const val RETRY_MILLIS = 30_000L
        const val MIN_SYNC_GAP_MILLIS = 30_000L
        const val NEW_PHOTO_TRIES = 4
        const val NEW_PHOTO_RETRY_MILLIS = 3_000L
    }
}
