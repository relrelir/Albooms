package com.familytv.tv.slideshow

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.familytv.shared.FamilyTv
import com.familytv.tv.BuildConfig
import com.familytv.tv.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val CROSSFADE_MILLIS = 1000
/** Unicode "first strong isolate" and "pop directional isolate": keep a name or a number in its own direction. */
private const val ISOLATE_START = "\u2068"
private const val ISOLATE_END = "\u2069"
private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("d 'ב'MMMM yyyy", Locale.forLanguageTag("he"))

/**
 * Full-screen slideshow, run with the remote: right/left = next/previous, OK = pause and details, Back = exit.
 * Until the TV is paired, the pairing QR covers it; OK puts that aside for now.
 */
@Composable
fun SlideshowScreen(viewModel: SlideshowViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val focusRequester = remember { FocusRequester() }

    // While paused, Back resumes the slideshow instead of leaving the app; on the album menu it closes it.
    BackHandler(enabled = state.paused || state.menu != null) {
        if (state.menu != null) viewModel.closeMenu() else viewModel.togglePause()
    }

    LifecycleStartEffect(viewModel) {
        viewModel.onScreenStarted()
        onStopOrDispose { viewModel.onScreenStopped() }
    }

    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .focusRequester(focusRequester)
                .focusable()
                .onKeyEvent { handleKey(it, state, viewModel) },
        ) {
            SlideshowLayers(state)
            state.menu?.let { AlbumMenuPanel(it, Modifier.align(Alignment.CenterStart)) }

            val pairing = state.pairing
            if (pairing != null && !state.pairingDismissed) PairingScreen(pairing)
        }
    }

    LaunchedEffect(Unit) { focusRequester.requestFocus() }
}

/**
 * The screensaver: the same slideshow, playing, without the remote (any button ends the
 * screensaver) and without the pairing QR.
 */
@Composable
fun DreamSlideshow(viewModel: SlideshowViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    LifecycleStartEffect(viewModel) {
        viewModel.onScreenStarted(dream = true)
        onStopOrDispose { viewModel.onScreenStopped() }
    }

    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) { SlideshowLayers(state) }
    }
}

/** The photo, with its badges and details; or a status message while there is none. */
@Composable
private fun BoxScope.SlideshowLayers(state: SlideshowState) {
    Crossfade(
        targetState = state.slide,
        animationSpec = tween(CROSSFADE_MILLIS),
        label = "slide",
    ) { slide ->
        if (slide != null) {
            Image(
                bitmap = slide.image,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        }
    }

    val slide = state.slide
    if (slide == null) {
        StatusMessage(state.status, Modifier.align(Alignment.Center))
    } else {
        if (state.paused) {
            InfoOverlay(slide, state.position, state.total, Modifier.align(Alignment.BottomCenter))
            Badge(stringResource(R.string.paused), Modifier.align(Alignment.TopStart).padding(48.dp))
            state.albumName?.let {
                Badge(stringResource(R.string.album_badge, it), Modifier.align(Alignment.TopCenter).padding(48.dp))
            }
        } else {
            // "לפני X שנים היום": each photo says how long ago it was.
            slide.memory?.let { Badge(it, Modifier.align(Alignment.TopStart).padding(48.dp)) }
        }
        if (state.offline) {
            Badge(stringResource(R.string.offline), Modifier.align(Alignment.TopEnd).padding(48.dp))
        }
    }

    state.notice?.let {
        Badge(it, Modifier.align(Alignment.TopCenter).padding(48.dp))
    }
}

private fun handleKey(event: KeyEvent, state: SlideshowState, viewModel: SlideshowViewModel): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    if (state.pairing != null && !state.pairingDismissed) {
        // On the pairing screen only OK does something (Back still leaves the app).
        return when (event.key) {
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                viewModel.dismissPairing()
                true
            }
            Key.Back -> false
            else -> true
        }
    }
    state.menu?.let {
        return when (event.key) {
            Key.DirectionUp -> {
                viewModel.moveMenu(-1)
                true
            }
            Key.DirectionDown -> {
                viewModel.moveMenu(1)
                true
            }
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                viewModel.chooseFromMenu()
                true
            }
            Key.Back -> false
            else -> true
        }
    }
    return when (event.key) {
        Key.DirectionUp, Key.DirectionDown -> {
            viewModel.openMenu()
            true
        }
        Key.DirectionRight, Key.MediaNext, Key.MediaFastForward -> {
            viewModel.next()
            true
        }
        Key.DirectionLeft, Key.MediaPrevious, Key.MediaRewind -> {
            viewModel.previous()
            true
        }
        Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.MediaPlayPause -> {
            viewModel.togglePause()
            true
        }
        else -> false
    }
}

@Composable
private fun StatusMessage(status: Status, modifier: Modifier = Modifier) {
    val (message, detail) = when (status) {
        Status.Loading -> stringResource(R.string.status_loading) to null
        Status.NotConfigured -> stringResource(R.string.status_not_configured) to null
        Status.Empty -> stringResource(R.string.status_empty, FamilyTv.DRIVE_FOLDER_NAME) to null
        is Status.NoConnection -> stringResource(R.string.status_no_connection) to status.detail
        Status.Ready -> return
    }
    Column(modifier = modifier.padding(64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = stringResource(R.string.app_name), style = MaterialTheme.typography.displaySmall)
        Spacer(Modifier.height(24.dp))
        Text(text = message, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        if (detail != null) {
            Spacer(Modifier.height(16.dp))
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.5f),
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(24.dp))
        Text(
            text = stringResource(R.string.version_label, BuildConfig.VERSION_NAME),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.5f),
        )
    }
}

/** Shown while paused: album, date, who uploaded it, and where we are in the slideshow. */
@Composable
private fun InfoOverlay(slide: Slide, position: Int, total: Int, modifier: Modifier = Modifier) {
    val photo = slide.photo
    val date = remember(photo.id, slide.memory) {
        val day = DATE_FORMAT.format(Instant.ofEpochMilli(photo.displayDateMillis).atZone(ZoneId.systemDefault()))
        if (slide.memory != null) "$day (${slide.memory})" else day
    }
    val album = slide.albumName ?: stringResource(R.string.info_no_album)
    // Names are often in English. Isolate them so they don't pull nearby numbers out of the Hebrew order.
    val uploader = slide.senderName?.let { stringResource(R.string.info_uploaded_by, "$ISOLATE_START$it$ISOLATE_END") }
    val place = stringResource(R.string.info_position, position, total)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))))
            .padding(start = 64.dp, end = 64.dp, top = 96.dp, bottom = 48.dp),
    ) {
        Text(text = album, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            text = listOfNotNull(date, uploader, place).joinToString("  ·  ") { "$ISOLATE_START$it$ISOLATE_END" },
            style = MaterialTheme.typography.titleMedium,
            color = Color.White.copy(alpha = 0.8f),
        )
    }
}

/** The album menu: all photos, then each album with photos to show. The remote's line is highlighted. */
@Composable
private fun AlbumMenuPanel(menu: AlbumMenu, modifier: Modifier = Modifier) {
    val first = (menu.selected - MENU_LINES / 2).coerceIn(0, (menu.items.size - MENU_LINES).coerceAtLeast(0))
    Column(
        modifier = modifier
            .padding(48.dp)
            .width(520.dp)
            .background(Color.Black.copy(alpha = 0.85f), RoundedCornerShape(24.dp))
            .padding(32.dp),
    ) {
        Text(stringResource(R.string.menu_title), style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(16.dp))
        menu.items.drop(first).take(MENU_LINES).forEachIndexed { offset, item ->
            val selected = first + offset == menu.selected
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        if (selected) Color.White.copy(alpha = 0.2f) else Color.Transparent,
                        RoundedCornerShape(12.dp),
                    )
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Text(
                    item.name ?: stringResource(R.string.album_all),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    stringResource(R.string.album_count, item.count),
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White.copy(alpha = 0.6f),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.menu_hint),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.6f),
        )
    }
}

private const val MENU_LINES = 7

@Composable
private fun Badge(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(50))
            .padding(horizontal = 20.dp, vertical = 10.dp),
    )
}
