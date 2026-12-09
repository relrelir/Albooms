package com.familytv.phone.home

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.familytv.phone.AlbumPicker
import com.familytv.phone.R
import com.familytv.phone.autosend.AutoFolder

/**
 * "תיקייה אוטומטית": choose an album in the phone's gallery; new photos in it go to the TV by
 * themselves. Needs permission to read all the gallery's photos.
 */
@Composable
fun AutoFolderCard(auto: AutoFolderViewModel = viewModel()) {
    val state by auto.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LifecycleResumeEffect(Unit) {
        auto.load()
        onPauseOrDispose { }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        auto.onPermissionResult()
    }
    val chooseFolder = {
        if (state.hasPermission) auto.openChooser() else permissions.launch(AutoFolder.permissions)
    }
    val background = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        auto.onBackgroundResult()
    }
    val askBackground: () -> Unit = {
        try {
            background.launch(backgroundRequest(context))
        } catch (e: ActivityNotFoundException) {
            background.launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
    LaunchedEffect(state.askBackground) {
        if (state.askBackground) {
            auto.backgroundAsked()
            askBackground()
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.auto_title), style = MaterialTheme.typography.titleSmall)
            val folder = state.folderName
            if (folder == null) {
                Text(stringResource(R.string.auto_how), style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = chooseFolder, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.auto_choose))
                }
            } else {
                Text(stringResource(R.string.auto_on, folder), style = MaterialTheme.typography.bodyMedium)
                if (!state.hasPermission) {
                    Text(
                        stringResource(R.string.auto_no_permission),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    OutlinedButton(
                        onClick = { permissions.launch(AutoFolder.permissions) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.auto_allow))
                    }
                } else if (!state.runsInBackground) {
                    Text(
                        stringResource(R.string.auto_background_limited),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    OutlinedButton(onClick = askBackground, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.auto_background_allow))
                    }
                }
                if (state.albums.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.share_album_label), style = MaterialTheme.typography.bodyMedium)
                        AlbumPicker(
                            albums = state.albums,
                            selectedId = state.albumId,
                            noneLabel = stringResource(R.string.album_none),
                            onSelect = auto::chooseAlbum,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = chooseFolder, enabled = !state.busy) {
                        Text(stringResource(R.string.auto_change))
                    }
                    TextButton(onClick = auto::stop, enabled = !state.busy) {
                        Text(stringResource(R.string.auto_stop))
                    }
                }
            }
            state.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (state.permissionRefused) {
                TextButton(onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }) {
                    Text(stringResource(R.string.auto_open_settings))
                }
            }
        }
    }

    state.buckets?.let { buckets ->
        AlertDialog(
            onDismissRequest = auto::closeChooser,
            title = { Text(stringResource(R.string.auto_choose_title)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(buckets, key = { it.id }) { bucket ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { auto.pick(bucket) }
                                .padding(vertical = 12.dp),
                        ) {
                            Text(bucket.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            Text(
                                stringResource(R.string.auto_bucket_count, bucket.count),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = auto::closeChooser) { Text(stringResource(R.string.auto_cancel)) } },
        )
    }

    state.confirming?.let { bucket ->
        AlertDialog(
            onDismissRequest = auto::cancelPick,
            title = { Text(stringResource(R.string.auto_confirm_title, bucket.name)) },
            text = { Text(stringResource(R.string.auto_confirm_text, bucket.name)) },
            confirmButton = { TextButton(onClick = auto::confirmPick) { Text(stringResource(R.string.auto_confirm_yes)) } },
            dismissButton = { TextButton(onClick = auto::cancelPick) { Text(stringResource(R.string.auto_cancel)) } },
        )
    }
}

/**
 * Android's own question, "let the app always run in the background?". The Google Play rule against
 * asking it does not apply: the family installs this app by hand.
 */
@SuppressLint("BatteryLife")
private fun backgroundRequest(context: Context) =
    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", context.packageName, null))
