package com.familytv.tv.slideshow

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.edit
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
import com.familytv.shared.FirestoreNames.State
import com.familytv.shared.PairingLink
import com.familytv.shared.drive.DriveClient
import com.familytv.shared.drive.DrivePhoto
import com.familytv.tv.BuildConfig
import com.familytv.tv.R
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

/** A photo on screen, with what the details layer shows: its album and who sent it. */
data class Slide(val photo: DrivePhoto, val image: ImageBitmap, val albumName: String?, val senderName: String?)

/** One line of the album menu: an album (or all photos, [albumId] null) and how many photos it shows. */
data class MenuItem(val albumId: String?, val name: String?, val count: Int)

/** The album menu (up/down on the remote), with the line the remote is on. */
data class AlbumMenu(val items: List<MenuItem>, val selected: Int)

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
    /** The album shown, null for all photos. */
    val albumName: String? = null,
    val menu: AlbumMenu? = null,
    /** A short message, for example the album a phone chose. */
    val notice: String? = null,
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
    /** The photo records: hidden, album, sender. */
    private var records: Map<String, RecordInfo> = link.records.value
    private val settings = application.getSharedPreferences("slideshow", Context.MODE_PRIVATE)
    /** The album shown (null: all photos), the time per photo and the order. Chosen on the TV or a phone; kept on the TV. */
    private var albumId: String? = settings.getString(KEY_ALBUM, null)
    private var intervalSec: Int = settings.getInt(KEY_INTERVAL, FamilyTv.DEFAULT_INTERVAL_SEC)
    private var order: String = settings.getString(KEY_ORDER, null) ?: State.ORDER_RANDOM
    /**
     * Play order: [drivePhotos] in the chosen album, without hidden ones. In random order it is
     * shuffled once, and new photos go right after the current one; by date it stays sorted.
     */
    private val playlist = mutableListOf<DrivePhoto>()
    private var currentId: String? = null
    private var playJob: Job? = null
    /** Firestore: new photos, hidden photos, commands. Runs only while the slideshow is on screen. */
    private var linkJob: Job? = null
    private var visible = false
    private var lastError: String? = null
    private var lastSyncOkAt = 0L
    private val syncRequests = Channel<Unit>(Channel.CONFLATED)
    private val intervalMillis get() = intervalSec * 1000L
    private var noticeJob: Job? = null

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
                link.records.collect { latest ->
                    if (latest == records) return@collect
                    val hiddenBefore = records.count { it.value.hidden }
                    records = latest
                    val hiddenNow = latest.count { it.value.hidden }
                    if (hiddenNow != hiddenBefore) Log.i(TAG, "Hidden photos: $hiddenNow")
                    if (drivePhotos.isNotEmpty()) mergePlaylist()
                    refreshDetails()
                }
            }
            viewModelScope.launch { link.albums.collect { refreshDetails() } }
            viewModelScope.launch { link.memberNames.collect { refreshDetails() } }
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
        // Sent to another album than the one shown: it waits in its album.
        if (ids.none { inChosenAlbum(it) }) {
            Log.i(TAG, "New photos $ids are in another album")
            syncRequests.trySend(Unit)
            return
        }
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
    override fun onCommand(type: String, payload: Map<String, Any?>) {
        when (type) {
            Command.NEXT -> next()
            Command.PREV -> previous()
            Command.PAUSE -> if (!_state.value.paused) togglePause()
            Command.PLAY -> if (_state.value.paused) togglePause()
            Command.SET_ALBUM -> chooseAlbum(payload[Command.PAYLOAD_ALBUM_ID] as? String, fromPhone = true)
            Command.SHOW_PHOTO -> (payload[Command.PAYLOAD_PHOTO_ID] as? String)?.let(::showPhoto)
            Command.SET_INTERVAL -> (payload[Command.PAYLOAD_INTERVAL_SEC] as? Number)?.toInt()
                ?.takeIf { it in MIN_INTERVAL_SEC..MAX_INTERVAL_SEC }
                ?.let(::setInterval)
            Command.SET_ORDER -> (payload[Command.PAYLOAD_ORDER] as? String)
                ?.takeIf { it == State.ORDER_RANDOM || it == State.ORDER_DATE }
                ?.let(::setOrder)
            else -> Log.i(TAG, "Unknown command $type")
        }
    }

    /** Remote up/down: the album menu, on the album shown now. Only albums with photos to show. */
    fun openMenu() {
        val playable = drivePhotos.filter { records[it.id]?.hidden != true }
        val counts = playable.groupingBy { records[it.id]?.albumId }.eachCount()
        val items = listOf(MenuItem(null, null, playable.size)) +
            link.albums.value.mapNotNull { album -> counts[album.id]?.let { MenuItem(album.id, album.name, it) } }
        val selected = items.indexOfFirst { it.albumId == albumId }.coerceAtLeast(0)
        _state.update { it.copy(menu = AlbumMenu(items, selected)) }
    }

    fun moveMenu(step: Int) = _state.update { state ->
        val menu = state.menu ?: return@update state
        state.copy(menu = menu.copy(selected = (menu.selected + step).coerceIn(0, menu.items.lastIndex)))
    }

    fun closeMenu() = _state.update { it.copy(menu = null) }

    /** Remote OK on the album menu. */
    fun chooseFromMenu() {
        val menu = _state.value.menu ?: return
        closeMenu()
        chooseAlbum(menu.items[menu.selected].albumId, fromPhone = false)
    }

    /** Shows only [newAlbumId]'s photos (null: all), from the start. An album with nothing to show is ignored. */
    private fun chooseAlbum(newAlbumId: String?, fromPhone: Boolean) {
        val name = newAlbumId?.let { id -> link.albums.value.firstOrNull { it.id == id }?.name }
        if (newAlbumId != null && (name == null || drivePhotos.none { inAlbum(it.id, newAlbumId) })) {
            Log.i(TAG, "Album $newAlbumId is unknown or has no photos to show")
            return
        }
        Log.i(TAG, "Album: ${newAlbumId ?: "all photos"}")
        albumId = newAlbumId
        settings.edit { putString(KEY_ALBUM, newAlbumId) }
        _state.update { it.copy(albumName = name) }
        if (fromPhone) notify(name ?: app.getString(R.string.album_all))
        restartPlaylist()
        report()
    }

    /** "הצג עכשיו" on a phone: jumps to the photo, even from another album (then all photos are shown). */
    private fun showPhoto(photoId: String) {
        if (records[photoId]?.hidden == true || drivePhotos.none { it.id == photoId }) {
            Log.i(TAG, "Photo $photoId is hidden or not in Drive")
            return
        }
        if (playlist.none { it.id == photoId }) {
            albumId = null
            settings.edit { remove(KEY_ALBUM) }
            _state.update { it.copy(albumName = null) }
            restartPlaylist(start = false)
        }
        Log.i(TAG, "A phone asked to show a photo now")
        startPlayer(playlist.indexOfFirst { it.id == photoId }, direction = 1)
    }

    private fun setInterval(seconds: Int) {
        Log.i(TAG, "Time per photo: $seconds seconds")
        intervalSec = seconds
        settings.edit { putInt(KEY_INTERVAL, seconds) }
        notify(app.getString(R.string.interval_notice, seconds))
        // The new time counts from now.
        if (!_state.value.paused && playlist.isNotEmpty() && visible) {
            startPlayer(currentIndex() + 1, direction = 1, waitFirst = true)
        }
        report()
    }

    private fun setOrder(newOrder: String) {
        Log.i(TAG, "Order: $newOrder")
        order = newOrder
        settings.edit { putString(KEY_ORDER, newOrder) }
        notify(app.getString(if (newOrder == State.ORDER_DATE) R.string.order_date_notice else R.string.order_random_notice))
        restartPlaylist()
        report()
    }

    /** A message on screen for a few seconds. */
    private fun notify(text: String) {
        noticeJob?.cancel()
        _state.update { it.copy(notice = text) }
        noticeJob = viewModelScope.launch {
            delay(NOTICE_MILLIS)
            _state.update { it.copy(notice = null) }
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
        report()
    }

    /** Tells the phones what is shown (Firestore is written only when they need it). */
    private fun report() {
        val photoId = currentId ?: return
        link.report(FamilyLink.Report(photoId, playing = !_state.value.paused, albumId, intervalSec, order))
    }

    private fun inAlbum(photoId: String, album: String?): Boolean =
        records[photoId]?.hidden != true && (album == null || records[photoId]?.albumId == album)

    private fun inChosenAlbum(photoId: String): Boolean = inAlbum(photoId, albumId)

    /** Album and sender of the photo on screen, once the records, albums or names arrive. */
    private fun refreshDetails() {
        val slide = _state.value.slide ?: return
        val updated = withDetails(slide.photo, slide.image)
        if (updated != slide) _state.update { it.copy(slide = updated) }
        val name = albumId?.let { id -> link.albums.value.firstOrNull { it.id == id }?.name }
        if (name != _state.value.albumName) _state.update { it.copy(albumName = name) }
    }

    private fun withDetails(photo: DrivePhoto, image: ImageBitmap): Slide {
        val record = records[photo.id]
        val album = record?.albumId?.let { id -> link.albums.value.firstOrNull { it.id == id }?.name } ?: photo.albumName
        val sender = record?.uploaderUid?.let { link.memberNames.value[it] } ?: photo.ownerName
        return Slide(photo, image, album, sender)
    }

    /** Starts the chosen album (or order) over: shuffled again, or from its oldest photo. */
    private fun restartPlaylist(start: Boolean = true) {
        playlist.clear()
        currentId = null
        mergePlaylist(autoStart = false)
        if (start && visible && playlist.isNotEmpty()) startPlayer(0, direction = 1)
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

    /** Rebuilds [playlist] from [drivePhotos]: the chosen album, without hidden photos, in the chosen order. */
    private fun mergePlaylist(autoStart: Boolean = true) {
        var fresh = drivePhotos.filter { inChosenAlbum(it.id) }.associateBy { it.id }
        if (fresh.isEmpty() && albumId != null) {
            // Every photo of the album was hidden, moved or deleted: back to all photos.
            Log.i(TAG, "The album has nothing left to show: showing all photos")
            albumId = null
            settings.edit { remove(KEY_ALBUM) }
            _state.update { it.copy(albumName = null) }
            fresh = drivePhotos.filter { inChosenAlbum(it.id) }.associateBy { it.id }
        }
        val oldIndex = currentIndex()
        val oldCurrent = playlist.getOrNull(oldIndex)
        // The photo on screen was hidden, moved or deleted: it leaves the screen at once.
        val currentGone = currentId != null && currentId !in fresh
        // Where to go on from: right after the current photo, or where it was.
        val insertAt: Int
        if (order == State.ORDER_DATE) {
            val sorted = fresh.values.sortedBy { it.displayDateMillis }
            insertAt = when {
                oldCurrent == null -> 0
                currentGone -> sorted.indexOfFirst { it.displayDateMillis >= oldCurrent.displayDateMillis }
                    .let { if (it < 0) 0 else it }
                else -> sorted.indexOfFirst { it.id == currentId } + 1
            }
            playlist.clear()
            playlist.addAll(sorted)
        } else {
            // Keep the current order, with fresh details (new resized-copy links); drop the rest.
            val kept = playlist.mapNotNull { fresh[it.id] }
            val keptIds = kept.mapTo(HashSet()) { it.id }
            val added = fresh.values.filter { it.id !in keptIds }.shuffled()
            insertAt = when {
                oldIndex < 0 -> 0
                currentGone -> playlist.subList(0, oldIndex).count { it.id in fresh }
                else -> kept.indexOfFirst { it.id == currentId } + 1
            }
            playlist.clear()
            playlist.addAll(kept)
            playlist.addAll(insertAt, added)
        }

        if (playlist.isEmpty()) {
            playJob?.cancel()
            currentId = null
            _state.update { it.copy(status = Status.Empty, slide = null, position = 0, total = 0) }
            return
        }
        _state.update { it.copy(position = currentIndex() + 1, total = playlist.size) }
        if (!autoStart) return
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
                    slide = withDetails(photo, image),
                    position = index + 1,
                    total = playlist.size,
                )
            }
            if (index >= 0) prefetch(playlist[(index + 1) % playlist.size])
            report()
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
        const val NOTICE_MILLIS = 4_000L
        const val MIN_INTERVAL_SEC = 3
        const val MAX_INTERVAL_SEC = 3600
        const val KEY_ALBUM = "album"
        const val KEY_INTERVAL = "interval_sec"
        const val KEY_ORDER = "order"
    }
}
