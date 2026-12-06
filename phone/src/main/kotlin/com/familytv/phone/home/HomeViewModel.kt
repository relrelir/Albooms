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
import com.familytv.phone.upload.QueueItem
import com.familytv.phone.upload.SentPhoto
import com.familytv.phone.upload.UploadQueue
import com.familytv.phone.upload.UploadWorker
import com.google.android.gms.common.api.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class HomeState(
    /** Signed in with Google (Firebase) and Drive access approved. */
    val signedIn: Boolean = false,
    val accountName: String? = null,
    /** Signed in, but not in the family list (members/) yet. */
    val notMember: Boolean = false,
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

    /** The screen shows again: refresh, and check again whether the admin has added the user. */
    fun onResume() {
        refresh()
        if (isSignedIn() && settings.isMember != true && !_state.value.busy) {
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
        _state.update { it.copy(notMember = !member) }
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
    }
}
