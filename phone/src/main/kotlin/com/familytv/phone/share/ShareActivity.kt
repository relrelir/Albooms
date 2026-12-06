package com.familytv.phone.share

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.familytv.phone.AlbumPicker
import com.familytv.phone.PhoneTheme
import com.familytv.phone.R
import kotlinx.coroutines.delay

/** Opens from the share menu ("שלח לטלוויזיה") with one or more photos. */
class ShareActivity : ComponentActivity() {

    private val viewModel: ShareViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        viewModel.setPhotos(sharedUris(intent))
        setContent {
            PhoneTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    ShareScreen(viewModel, onClose = ::finish)
                }
            }
        }
    }

    /** The photos in the share, from the extras and from the clip data (some apps fill only one). */
    private fun sharedUris(intent: Intent): List<Uri> {
        val uris = linkedSetOf<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND ->
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(uris::add)
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.let(uris::addAll)
        }
        intent.clipData?.let { clip -> for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let(uris::add) }
        return uris.toList()
    }
}

/** Location in gallery photos (Android 10+) and notifications (Android 13+). Both are optional. */
private fun ComponentActivity.missingPermissions(): Array<String> = buildList {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(Manifest.permission.ACCESS_MEDIA_LOCATION)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
}.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }.toTypedArray()

@Composable
private fun ShareScreen(viewModel: ShareViewModel, onClose: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = androidx.activity.compose.LocalActivity.current as ComponentActivity

    val signIn = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        viewModel.onSignInResult(it.resultCode, it.data)
    }
    LaunchedEffect(state.signInScreen) {
        val screen = state.signInScreen ?: return@LaunchedEffect
        viewModel.onSignInScreenOpened()
        signIn.launch(IntentSenderRequest.Builder(screen).build())
    }
    // Whatever the answers, sending goes on; without them only the location or the notifications are missing.
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        viewModel.send(activity)
    }
    val onSend = {
        val missing = activity.missingPermissions()
        if (missing.isEmpty()) viewModel.send(activity) else permissions.launch(missing)
    }

    val phase = state.phase
    if (phase is SharePhase.Done && phase.failed.isEmpty()) {
        LaunchedEffect(phase) {
            delay(1500)
            onClose()
        }
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.share_title), style = MaterialTheme.typography.headlineSmall)

            if (state.previews.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.previews) { preview ->
                        Image(
                            bitmap = preview,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(96.dp)
                                .clip(RoundedCornerShape(12.dp)),
                        )
                    }
                }
            }
            Text(
                pluralStringResource(R.plurals.share_count, state.photoCount, state.photoCount),
                style = MaterialTheme.typography.bodyLarge,
            )

            when (phase) {
                SharePhase.Ready -> {
                    if (state.albums.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(stringResource(R.string.share_album_label), style = MaterialTheme.typography.bodyLarge)
                            AlbumPicker(
                                albums = state.albums,
                                selectedId = state.albumId,
                                noneLabel = stringResource(R.string.album_none),
                                onSelect = viewModel::chooseAlbum,
                            )
                        }
                    }
                    Button(onClick = onSend, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.share_send))
                    }
                    TextButton(onClick = onClose) { Text(stringResource(R.string.share_cancel)) }
                }
                is SharePhase.Working -> {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.share_preparing, phase.done + 1, phase.total))
                }
                is SharePhase.Done -> {
                    Text(doneText(phase), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
                    Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.share_close))
                    }
                }
                is SharePhase.Problem -> {
                    Text(
                        phase.message,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                    Button(onClick = onSend, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.share_try_again))
                    }
                    TextButton(onClick = onClose) { Text(stringResource(R.string.share_cancel)) }
                }
            }
        }
    }
}

@Composable
private fun doneText(done: SharePhase.Done): String = buildList {
    if (done.added > 0) add(pluralStringResource(R.plurals.share_done_added, done.added, done.added))
    if (done.duplicates > 0) add(pluralStringResource(R.plurals.share_done_duplicates, done.duplicates, done.duplicates))
    if (done.failed.isNotEmpty()) add(stringResource(R.string.share_done_failed, done.failed.joinToString(", ")))
}.joinToString("\n")
