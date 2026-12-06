package com.familytv.phone.home

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.familytv.phone.R
import com.familytv.phone.family.Family

/** Admin only: requests to join, and the family list. */
@Composable
fun FamilyCard(family: FamilyViewModel = viewModel()) {
    val state by family.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        family.load()
        onPauseOrDispose { }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.family_title), style = MaterialTheme.typography.titleSmall)
            if (state.requests.isNotEmpty()) {
                Text(stringResource(R.string.family_requests), style = MaterialTheme.typography.bodyMedium)
                state.requests.forEach { request ->
                    Column {
                        Text(request.name, style = MaterialTheme.typography.bodyLarge)
                        Text(request.email, style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { family.startApprove(request) }, enabled = !state.busy) {
                                Text(stringResource(R.string.family_approve))
                            }
                            OutlinedButton(onClick = { family.decline(request) }, enabled = !state.busy) {
                                Text(stringResource(R.string.family_decline))
                            }
                        }
                    }
                }
                HorizontalDivider()
            }
            state.members.forEach { person ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        if (person.isAdmin) stringResource(R.string.family_admin_name, person.name) else person.name,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    if (!person.isAdmin && person.uid != state.myUid) {
                        TextButton(onClick = { family.startRemove(person) }, enabled = !state.busy) {
                            Text(stringResource(R.string.family_remove))
                        }
                    }
                }
            }
            Text(
                stringResource(R.string.family_how),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
    state.approving?.let { ApproveDialog(it, onConfirm = family::approve, onDismiss = family::cancelApprove) }
    state.shareWith?.let { email -> ShareReminder(email, family.folderUrl, onDismiss = family::closeShareReminder) }
    state.removing?.let { person ->
        AlertDialog(
            onDismissRequest = family::cancelRemove,
            title = { Text(stringResource(R.string.family_remove_title)) },
            text = { Text(stringResource(R.string.family_remove_text, person.name)) },
            confirmButton = { TextButton(onClick = family::remove) { Text(stringResource(R.string.family_remove)) } },
            dismissButton = { TextButton(onClick = family::cancelRemove) { Text(stringResource(R.string.pair_cancel)) } },
        )
    }
}

/** The name the TV shows under their photos ("נשלחה על ידי …"); their Google name to start with. */
@Composable
private fun ApproveDialog(request: Family.Request, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable(request.uid) { mutableStateOf(request.name.take(Family.MAX_MEMBER_NAME)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.family_approve_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(request.email, style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(Family.MAX_MEMBER_NAME) },
                    label = { Text(stringResource(R.string.family_approve_name)) },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) {
                Text(stringResource(R.string.family_approve))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.pair_cancel)) } },
    )
}

/**
 * Approved, but sending photos also needs the Drive folder shared with them (as editor). The app
 * cannot share it itself (it sees only its own files), so it copies the email and opens the folder.
 */
@Composable
private fun ShareReminder(email: String, folderUrl: String?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.family_share_title)) },
        text = { Text(stringResource(R.string.family_share_text, email)) },
        confirmButton = {
            if (folderUrl != null) {
                TextButton(onClick = {
                    openFolder(context, email, folderUrl)
                    onDismiss()
                }) { Text(stringResource(R.string.family_share_open)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.family_share_later)) } },
    )
}

private fun openFolder(context: Context, email: String, folderUrl: String) {
    context.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText(email, email))
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(folderUrl)))
        Toast.makeText(context, R.string.family_share_copied, Toast.LENGTH_LONG).show()
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, R.string.family_no_browser, Toast.LENGTH_LONG).show()
    }
}
