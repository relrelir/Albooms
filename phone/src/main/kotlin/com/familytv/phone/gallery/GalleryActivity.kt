package com.familytv.phone.gallery

import android.os.Bundle
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.familytv.phone.AlbumPicker
import com.familytv.phone.PhoneTheme
import com.familytv.phone.R
import com.familytv.phone.family.Albums
import com.familytv.shared.FirestoreNames.Album
import kotlinx.coroutines.delay

/** "הגלריה המשותפת": all the family's photos. Family members only (the home screen opens it). */
class GalleryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PhoneTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    GalleryScreen()
                }
            }
        }
    }
}

@Composable
private fun GalleryScreen(viewModel: GalleryViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    LaunchedEffect(state.message) {
        if (state.message != null) {
            delay(MESSAGE_MILLIS)
            viewModel.clearMessage()
        }
    }
    Scaffold { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.gallery_title),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { activity?.finish() }) { Text(stringResource(R.string.gallery_back)) }
            }
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            Filters(state, viewModel)
            val shown = state.shown
            Text(
                pluralStringResource(R.plurals.gallery_count, shown.size, shown.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.message?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth())
            }
            if (shown.isEmpty() && !state.loading) {
                Text(stringResource(R.string.gallery_empty), style = MaterialTheme.typography.bodyLarge)
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(104.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1f),
            ) {
                items(shown, key = { it.id }) { photo ->
                    Thumb(
                        photo,
                        ContentScale.Crop,
                        Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(4.dp))
                            .clickable { viewModel.select(photo.id) },
                    )
                }
            }
        }
    }
    state.selected?.let { PhotoDialog(it, state, viewModel) }
    if (state.managingAlbums) AlbumsDialog(state.albums, viewModel)
}

/** Which TV (when there are several), which album and who sent it. */
@Composable
private fun Filters(state: GalleryState, viewModel: GalleryViewModel) {
    if (state.tvs.size > 1) {
        ChipRow {
            Text(stringResource(R.string.gallery_tv), style = MaterialTheme.typography.bodyMedium)
            state.tvs.forEach { tv ->
                FilterChip(selected = tv.id == state.tvId, onClick = { viewModel.selectTv(tv.id) }, label = { Text(tv.name) })
            }
        }
    }
    ChipRow {
        FilterChip(
            selected = state.albumFilter == null,
            onClick = { viewModel.filterAlbum(null) },
            label = { Text(stringResource(R.string.gallery_all_albums)) },
        )
        state.albums.forEach { album ->
            val count = state.photos.count { it.albumId == album.id }
            FilterChip(
                selected = state.albumFilter == album.id,
                onClick = { viewModel.filterAlbum(album.id) },
                label = { Text(stringResource(R.string.gallery_album_count, album.name, count)) },
            )
        }
        if (state.photos.any { it.albumId == null }) {
            FilterChip(
                selected = state.albumFilter == GalleryViewModel.NONE,
                onClick = { viewModel.filterAlbum(GalleryViewModel.NONE) },
                label = { Text(stringResource(R.string.album_none)) },
            )
        }
        if (state.isAdmin) {
            TextButton(onClick = viewModel::openAlbums) { Text(stringResource(R.string.gallery_manage_albums)) }
        }
    }
    if (state.senders.size > 1) {
        ChipRow {
            FilterChip(
                selected = state.senderFilter == null,
                onClick = { viewModel.filterSender(null) },
                label = { Text(stringResource(R.string.gallery_all_senders)) },
            )
            state.senders.forEach { sender ->
                val name = if (sender == GalleryViewModel.NONE) stringResource(R.string.gallery_from_drive)
                else state.names[sender] ?: stringResource(R.string.gallery_unknown_sender)
                FilterChip(
                    selected = state.senderFilter == sender,
                    onClick = { viewModel.filterSender(sender) },
                    label = { Text(name) },
                )
            }
        }
    }
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
    ) { content() }
}

/** One photo: who sent it and when, show it on the TV now, move it to another album, hide it. */
@Composable
private fun PhotoDialog(photo: CatalogPhoto, state: GalleryState, viewModel: GalleryViewModel) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = { viewModel.select(null) },
        confirmButton = {
            TextButton(onClick = { viewModel.select(null) }) { Text(stringResource(R.string.remote_close)) }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                Thumb(
                    photo,
                    ContentScale.Fit,
                    Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .clip(RoundedCornerShape(8.dp)),
                    background = Color.Black,
                )
                val from = when (val uid = photo.uploaderUid) {
                    null -> stringResource(R.string.remote_from_drive)
                    else -> stringResource(R.string.remote_from, state.names[uid] ?: stringResource(R.string.gallery_unknown_sender))
                }
                Text(from, style = MaterialTheme.typography.bodyMedium)
                if (photo.dateMillis > 0) {
                    val date = DateUtils.formatDateTime(
                        context,
                        photo.dateMillis,
                        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR,
                    )
                    Text(stringResource(R.string.gallery_date, date), style = MaterialTheme.typography.bodyMedium)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.gallery_album), style = MaterialTheme.typography.bodyMedium)
                    AlbumPicker(
                        albums = state.albums,
                        selectedId = photo.albumId,
                        noneLabel = stringResource(R.string.album_none),
                        onSelect = { if (it != photo.albumId) viewModel.move(photo.id, it) },
                    )
                }
                if (state.tvId != null) {
                    Button(onClick = { viewModel.showNow(photo.id) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.gallery_show_now))
                    }
                }
                OutlinedButton(onClick = { viewModel.hide(photo.id) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.remote_hide))
                }
                state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
    )
}

/** Admin only: the albums, a new one, and renaming. */
@Composable
private fun AlbumsDialog(albums: List<Albums.Info>, viewModel: GalleryViewModel) {
    // null: closed; an album: renaming it; an album with an empty ID: a new one.
    var editing by remember { mutableStateOf<Albums.Info?>(null) }
    AlertDialog(
        onDismissRequest = viewModel::closeAlbums,
        title = { Text(stringResource(R.string.gallery_manage_albums)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                albums.forEach { album ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(album.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        TextButton(onClick = { editing = album }) { Text(stringResource(R.string.gallery_rename)) }
                    }
                }
                Spacer(Modifier.height(4.dp))
                OutlinedButton(onClick = { editing = Albums.Info("", "") }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.gallery_new_album))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = viewModel::closeAlbums) { Text(stringResource(R.string.remote_close)) }
        },
    )
    editing?.let { album ->
        NameDialog(
            title = stringResource(if (album.id.isEmpty()) R.string.gallery_new_album else R.string.gallery_rename),
            initial = album.name,
            onConfirm = { name ->
                if (album.id.isEmpty()) viewModel.createAlbum(name) else viewModel.renameAlbum(album.id, name)
                editing = null
            },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun NameDialog(title: String, initial: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(Album.MAX_NAME) },
                label = { Text(stringResource(R.string.gallery_album_name)) },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) {
                Text(stringResource(R.string.gallery_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.pair_cancel)) }
        },
    )
}

/** A photo's thumbnail, read from Firestore the first time it is shown; a plain square until then. */
@Composable
private fun Thumb(photo: CatalogPhoto, contentScale: ContentScale, modifier: Modifier, background: Color = Color.DarkGray) {
    val bitmap by produceState(ThumbCache.peek(photo.thumb), photo.thumb) { value = ThumbCache.load(photo.id, photo.thumb) }
    Box(modifier.background(background), contentAlignment = Alignment.Center) {
        bitmap?.let {
            val image = remember(it) { it.asImageBitmap() }
            Image(image, contentDescription = null, contentScale = contentScale, modifier = Modifier.fillMaxSize())
        }
    }
}

private const val MESSAGE_MILLIS = 5_000L
