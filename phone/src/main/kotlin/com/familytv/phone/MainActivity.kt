package com.familytv.phone

import android.os.Bundle
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.familytv.phone.home.HomeState
import com.familytv.phone.home.HomeViewModel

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
            if (state.signedIn && !state.notMember) {
                Text(
                    stringResource(R.string.home_how_to_send),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            QueueCard(state, onRetry = viewModel::retryFailed)
            if (state.isAdmin) {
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
                state.recent.take(5).forEach {
                    val ago = DateUtils.getRelativeTimeSpanString(it.sentAt).toString()
                    Text("${it.name} · $ago", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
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
