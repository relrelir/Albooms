package com.familytv.phone

import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.familytv.phone.gallery.GalleryActivity
import com.familytv.phone.home.AutoFolderCard
import com.familytv.phone.home.FamilyCard
import com.familytv.phone.home.HiddenPhoto
import com.familytv.phone.home.HomeState
import com.familytv.phone.home.HomeViewModel
import com.familytv.phone.home.RemoteState
import com.familytv.phone.home.RemoteViewModel
import com.familytv.phone.family.Albums
import com.familytv.shared.FamilyTv
import com.familytv.shared.FirestoreNames.State
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PhoneTheme {
                // The family reads Hebrew, so the layout is right-to-left whatever the phone's language.
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    HomeScreen()
                }
            }
        }
    }
}

@Composable
private fun HomeScreen(viewModel: HomeViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    val signIn = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        viewModel.onSignInResult(it.resultCode, it.data)
    }
    LaunchedEffect(state.signInScreen) {
        val screen = state.signInScreen ?: return@LaunchedEffect
        viewModel.onSignInScreenOpened()
        signIn.launch(IntentSenderRequest.Builder(screen).build())
    }
    LifecycleResumeEffect(Unit) {
        viewModel.onResume()
        onPauseOrDispose { }
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)

            val activity = LocalActivity.current
            AccountCard(state, onSignIn = { activity?.let(viewModel::signIn) })
            if (state.isMember) {
                RemoteCard()
                OutlinedButton(
                    onClick = { activity?.startActivity(Intent(activity, GalleryActivity::class.java)) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.home_gallery))
                }
            }
            if (state.signedIn && !state.notMember) {
                Text(
                    stringResource(R.string.home_how_to_send),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            QueueCard(state, onRetry = viewModel::retryFailed)
            if (state.isMember) AutoFolderCard()
            if (state.isAdmin) {
                FamilyCard()
                TvsCard(busy = state.busy, onPair = { activity?.let(viewModel::scanTv) })
            }

            if (state.tvToPair != null) {
                TvNameDialog(onConfirm = viewModel::pairTv, onDismiss = viewModel::cancelPairTv)
            }

            state.message?.let {
                SelectionContainer {
                    Text(it, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.version_label, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AccountCard(state: HomeState, onSignIn: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.signedIn) {
                val account = state.accountName
                Text(
                    if (account != null) stringResource(R.string.home_signed_in_as, account)
                    else stringResource(R.string.home_signed_in_no_name),
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (state.notMember) {
                    Text(
                        stringResource(R.string.home_not_member),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            } else {
                Text(stringResource(R.string.home_not_signed_in), style = MaterialTheme.typography.bodyLarge)
                Button(onClick = onSignIn, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.home_sign_in))
                }
            }
        }
    }
}

@Composable
private fun QueueCard(state: HomeState, onRetry: () -> Unit) {
    if (state.waiting == 0 && state.failed.isEmpty() && state.recent.isEmpty()) return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            state.progress?.let { (done, total) ->
                Text(stringResource(R.string.home_sending, done + 1, total), style = MaterialTheme.typography.bodyLarge)
                LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
            }
            if (state.progress == null && state.waiting > 0) {
                Text(
                    pluralStringResource(R.plurals.home_waiting, state.waiting, state.waiting),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            if (state.failed.isNotEmpty()) {
                Text(
                    pluralStringResource(R.plurals.home_failed, state.failed.size, state.failed.size),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyLarge,
                )
                state.failed.forEach {
                    Text("${it.displayName}: ${it.error}", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.home_retry))
                }
            }
            if (state.recent.isNotEmpty()) {
                Text(stringResource(R.string.home_recent), style = MaterialTheme.typography.titleSmall)
                val now = rememberNow()
                state.recent.take(5).forEach {
                    val ago = if (now - it.sentAt < DateUtils.MINUTE_IN_MILLIS) stringResource(R.string.home_just_now)
                    else DateUtils.getRelativeTimeSpanString(it.sentAt, now, DateUtils.MINUTE_IN_MILLIS).toString()
                    Text("${it.name} · $ago", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** The time now, again every half minute while the screen is shown, so "לפני X דקות" stays right. */
@Composable
private fun rememberNow(): Long {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(System.currentTimeMillis(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = System.currentTimeMillis()
                delay(30_000)
            }
        }
    }
    return now
}

/** "עכשיו בטלוויזיה": what the TV shows, its buttons, and hiding photos from it. Family members only. */
@Composable
private fun RemoteCard(remote: RemoteViewModel = viewModel()) {
    val state by remote.state.collectAsStateWithLifecycle()
    // Only while the screen is open does the TV report every photo it shows.
    LifecycleResumeEffect(Unit) {
        remote.start()
        onPauseOrDispose { remote.stop() }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(R.string.remote_title),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.fillMaxWidth(),
            )
            if (state.tvs.size > 1) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                ) {
                    state.tvs.forEach { tv ->
                        FilterChip(
                            selected = tv.id == state.tvId,
                            onClick = { remote.selectTv(tv.id) },
                            label = { Text(tv.name) },
                        )
                    }
                }
            }
            when {
                state.loading -> Text(stringResource(R.string.remote_waiting), style = MaterialTheme.typography.bodyMedium)
                state.tvId == null -> Text(stringResource(R.string.remote_no_tv), style = MaterialTheme.typography.bodyMedium)
                else -> NowOnTv(state, remote)
            }
            TextButton(onClick = remote::openHidden) { Text(stringResource(R.string.remote_hidden_list)) }
            state.message?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            }
        }
    }
    state.hiddenList?.let { HiddenDialog(it, onRestore = remote::restore, onDismiss = remote::closeHidden) }
}

@Composable
private fun NowOnTv(state: RemoteState, remote: RemoteViewModel) {
    val now = state.now
    Box(
        Modifier
            .fillMaxWidth()
            .height(200.dp)
            .background(Color.Black, RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        when {
            now?.thumb != null -> Image(
                now.thumb,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
            now != null -> Text(
                stringResource(R.string.remote_no_preview),
                color = Color.White,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
    val caption = listOfNotNull(
        when {
            now?.from != null -> stringResource(R.string.remote_from, now.from)
            now?.fromDrive == true -> stringResource(R.string.remote_from_drive)
            else -> null
        },
        if (!state.playing) stringResource(R.string.remote_paused) else null,
    ).joinToString(" · ")
    if (caption.isNotEmpty()) Text(caption, style = MaterialTheme.typography.bodyMedium)
    when (state.answering) {
        null -> Text(
            stringResource(R.string.remote_waiting),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        false -> Text(
            stringResource(R.string.remote_not_answering),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
        )
        true -> Unit
    }
    // Right to left: "הקודמת" on the right, "הבאה" on the left, as the photos move.
    val buttonPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = remote::previous, contentPadding = buttonPadding, modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.remote_prev))
        }
        Button(onClick = remote::togglePlay, contentPadding = buttonPadding, modifier = Modifier.weight(1f)) {
            Text(stringResource(if (state.playing) R.string.remote_pause else R.string.remote_play))
        }
        OutlinedButton(onClick = remote::next, contentPadding = buttonPadding, modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.remote_next))
        }
    }
    OutlinedButton(
        onClick = remote::hideCurrent,
        enabled = now?.hasRecord == true,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(stringResource(R.string.remote_hide))
    }
    PlaySettings(state, remote)
}

/** What the TV shows (album), seconds per photo and order. Each change is a command to the TV. */
@Composable
private fun PlaySettings(state: RemoteState, remote: RemoteViewModel) {
    // "לפני X שנים היום" comes first; the TV says so if today has no photos from earlier years.
    val onThisDay = Albums.Info(State.ALBUM_ON_THIS_DAY, stringResource(R.string.remote_on_this_day))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(stringResource(R.string.remote_album), style = MaterialTheme.typography.bodyMedium)
        AlbumPicker(
            albums = listOf(onThisDay) + state.albums,
            selectedId = state.albumId,
            noneLabel = stringResource(R.string.album_all),
            onSelect = remote::chooseAlbum,
        )
    }
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { open = !open }) {
        Text(stringResource(if (open) R.string.remote_settings_close else R.string.remote_settings))
    }
    if (!open) return
    Text(stringResource(R.string.remote_interval), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth())
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
    ) {
        FamilyTv.INTERVAL_CHOICES_SEC.forEach { seconds ->
            FilterChip(
                selected = seconds == state.intervalSec,
                onClick = { remote.setInterval(seconds) },
                label = { Text(stringResource(R.string.remote_seconds, seconds)) },
            )
        }
    }
    Text(stringResource(R.string.remote_order), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        FilterChip(
            selected = state.order == State.ORDER_RANDOM,
            onClick = { remote.setOrder(State.ORDER_RANDOM) },
            label = { Text(stringResource(R.string.remote_order_random)) },
        )
        FilterChip(
            selected = state.order == State.ORDER_DATE,
            onClick = { remote.setOrder(State.ORDER_DATE) },
            label = { Text(stringResource(R.string.remote_order_date)) },
        )
    }
}

@Composable
private fun HiddenDialog(photos: List<HiddenPhoto>, onRestore: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.remote_hidden_list)) },
        text = {
            if (photos.isEmpty()) {
                Text(stringResource(R.string.remote_hidden_empty))
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.heightIn(max = 420.dp),
                ) {
                    items(photos, key = { it.id }) { photo ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f)
                                    .background(Color.Black, RoundedCornerShape(8.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                photo.thumb?.let {
                                    Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                                }
                            }
                            TextButton(onClick = { onRestore(photo.id) }) { Text(stringResource(R.string.remote_restore)) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.remote_close)) }
        },
    )
}

/** Admin only: pair a new TV by scanning the QR it shows. */
@Composable
private fun TvsCard(busy: Boolean, onPair: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.tvs_title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.tvs_how), style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = onPair, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.tvs_pair))
            }
        }
    }
}

@Composable
private fun TvNameDialog(onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    val default = stringResource(R.string.pair_name_default)
    var name by rememberSaveable { mutableStateOf(default) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pair_name_title)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(MAX_TV_NAME) },
                label = { Text(stringResource(R.string.pair_name_label)) },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name) }) { Text(stringResource(R.string.pair_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.pair_cancel)) }
        },
    )
}

/** As in firestore.rules. */
private const val MAX_TV_NAME = 40
