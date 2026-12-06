package com.familytv.phone.home

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.util.Log
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import com.familytv.phone.PhoneSettings
import com.familytv.phone.R
import com.familytv.phone.drive.DriveAccess
import com.familytv.phone.family.FamilyAccount
import com.familytv.phone.family.TvPairing
import com.familytv.phone.upload.QueueItem
import com.familytv.phone.upload.SentPhoto
import com.familytv.phone.upload.UploadQueue
import com.familytv.phone.upload.UploadWorker
import com.familytv.shared.PairingLink
import com.google.android.gms.common.api.ApiException
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

data class HomeState(
    /** Signed in with Google (Firebase) and Drive access approved. */
    val signedIn: Boolean = false,
    val accountName: String? = null,
    /** Signed in, but not in the family list (members/) yet. */
    val notMember: Boolean = false,
    /** Signed in and in the family list: may use the remote control. */
    val isMember: Boolean = false,
    /** The family admin: may pair TVs. */
    val isAdmin: Boolean = false,
    /** A TV's QR was scanned: ask for its name, then pair it. */
    val tvToPair: PairingLink? = null,
    val waiting: Int = 0,
    val failed: List<QueueItem> = emptyList(),
    val recent: List<SentPhoto> = emptyList(),
    /** "2 of 5" while sending, else null. */
    val progress: Pair<Int, Int>? = null,
    val message: String? = null,
    val busy: Boolean = false,
    val signInScreen: PendingIntent? = null,
)

class HomeViewModel(app: Application) : AndroidViewModel(app) {

    private val settings = PhoneSettings(app)
    private val access = DriveAccess(app)
    private val account = FamilyAccount(app)
    private val queue = UploadQueue(app)

    private val _state = MutableStateFlow(HomeState())
    val state: StateFlow<HomeState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            UploadWorker.observe(app).collect { infos ->
                val running = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
                val progress = running?.progress?.let { data ->
                    val total = data.getInt(UploadWorker.KEY_TOTAL, 0)
                    if (total > 0) data.getInt(UploadWorker.KEY_DONE, 0) to total else null
                }
                refresh(progress)
            }
        }
        // Photos left from before (no network, or the app was closed): send them now.
        viewModelScope.launch(Dispatchers.IO) {
            if (isSignedIn() && queue.pending().isNotEmpty()) UploadWorker.start(app)
        }
    }

    /**
     * The screen shows again: refresh, and read the user's place in the family again (the admin may
     * have added them, and the admin role is read from there too). Two small reads.
     */
    fun onResume() {
        refresh()
        if (isSignedIn() && !_state.value.busy) {
            viewModelScope.launch { checkMembership() }
        }
    }

    private fun refresh(progress: Pair<Int, Int>? = _state.value.progress) {
        viewModelScope.launch {
            val (waiting, failed, recent) = withContext(Dispatchers.IO) {
                Triple(queue.pending().size, queue.failed(), queue.recent())
            }
            _state.update {
                it.copy(
                    signedIn = isSignedIn(),
                    accountName = settings.accountName,
                    notMember = isSignedIn() && settings.isMember == false,
                    isMember = isSignedIn() && settings.isMember == true,
                    isAdmin = isSignedIn() && settings.isMember == true && settings.isAdmin,
                    waiting = waiting,
                    failed = failed,
                    recent = recent,
                    progress = progress,
                )
            }
        }
    }

    /** "התחברות עם גוגל": Google account (Firebase), then Drive access for the same account. */
    fun signIn(activity: Activity) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, message = null) }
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
                _state.update { it.copy(busy = false, message = text(R.string.home_sign_in_cancelled)) }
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
            _state.update { it.copy(busy = false, message = text(R.string.home_sign_in_cancelled)) }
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

    fun retryFailed() {
        viewModelScope.launch(Dispatchers.IO) {
            queue.retryFailed()
            UploadWorker.start(getApplication())
            refresh()
        }
    }

    /** "חיבור טלוויזיה" (admin only): scan the QR the TV shows, then ask for its name. */
    fun scanTv(activity: Activity) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            val message = try {
                when (val scan = TvPairing.scan(activity)) {
                    is TvPairing.Scan.Found -> {
                        _state.update { it.copy(tvToPair = scan.link) }
                        null
                    }
                    TvPairing.Scan.NotATv -> text(R.string.pair_not_a_tv)
                    TvPairing.Scan.ScannerDownloading -> text(R.string.pair_scanner_downloading)
                    TvPairing.Scan.Cancelled -> null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "QR scan failed", e)
                text(R.string.pair_failed, e.message ?: e.toString())
            }
            _state.update { it.copy(busy = false, message = message) }
        }
    }

    fun cancelPairTv() = _state.update { it.copy(tvToPair = null) }

    /** The name was given: create the TV in Firestore. The TV sees it within seconds and drops its QR. */
    fun pairTv(name: String) {
        val link = _state.value.tvToPair ?: return
        val uid = account.user?.uid ?: return
        val tvName = name.trim().ifEmpty { text(R.string.pair_name_default) }
        _state.update { it.copy(tvToPair = null, busy = true, message = null) }
        viewModelScope.launch {
            val message = try {
                withTimeout(PAIR_TIMEOUT_MILLIS) { TvPairing.pair(link, tvName, uid) }
                text(R.string.pair_done, tvName)
            } catch (e: TimeoutCancellationException) {
                text(R.string.pair_offline)
            } catch (e: CancellationException) {
                throw e
            } catch (e: FirebaseFirestoreException) {
                Log.w(TAG, "Pairing refused", e)
                if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) text(R.string.pair_refused)
                else text(R.string.pair_failed, e.message.orEmpty())
            } catch (e: Exception) {
                Log.w(TAG, "Pairing failed", e)
                text(R.string.pair_failed, e.message ?: e.toString())
            }
            _state.update { it.copy(busy = false, message = message) }
        }
    }

    private suspend fun driveApproved() {
        settings.signedIn = true
        val member = checkMembership()
        _state.update {
            it.copy(
                busy = false,
                message = if (member == false) null else text(R.string.home_signed_in),
            )
        }
        if (member != false) UploadWorker.start(getApplication())
        refresh()
    }

    /** Asks Firestore whether the user is in the family list. Null when Firestore cannot be reached. */
    private suspend fun checkMembership(): Boolean? {
        val member = try {
            account.refresh()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not check membership", e)
            return null
        }
        _state.update { it.copy(notMember = !member, isMember = member, isAdmin = member && settings.isAdmin) }
        if (member && withContext(Dispatchers.IO) { queue.pending().isNotEmpty() }) UploadWorker.start(getApplication())
        return member
    }

    private fun isSignedIn(): Boolean = settings.signedIn && account.user != null

    private fun fail(e: Exception) {
        Log.w(TAG, "Sign-in failed", e)
        val message = if (e is ApiException) {
            text(R.string.home_sign_in_error, e.statusCode, e.message.orEmpty())
        } else {
            e.message ?: e.toString()
        }
        _state.update { it.copy(busy = false, message = message) }
    }

    private fun text(id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    private companion object {
        const val TAG = "FamilyTvHome"
        const val PAIR_TIMEOUT_MILLIS = 20_000L
    }
}
