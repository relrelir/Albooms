package com.familytv.phone.home

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.familytv.phone.PhoneSettings
import com.familytv.phone.R
import com.familytv.phone.family.Family
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

data class FamilyState(
    val requests: List<Family.Request> = emptyList(),
    val members: List<Family.Person> = emptyList(),
    /** Approving this request: the admin picks the name the TV shows. */
    val approving: Family.Request? = null,
    /** Just approved: remind the admin to share the Drive folder with this email. */
    val shareWith: String? = null,
    /** Asking the admin to confirm taking this person out of the family. */
    val removing: Family.Person? = null,
    val myUid: String? = null,
    val busy: Boolean = false,
    val message: String? = null,
)

/**
 * The admin's family screen: requests to join (approve or decline), and the family list. Whoever is
 * approved also needs the Drive folder shared with them, which only Drive itself can do.
 */
class FamilyViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = PhoneSettings(app)

    private val _state = MutableStateFlow(FamilyState())
    val state: StateFlow<FamilyState> = _state.asStateFlow()

    /** The family folder in Drive, to share it with a new member. */
    val folderUrl: String? get() = settings.driveFolderId?.let { "https://drive.google.com/drive/folders/$it" }

    /** The screen shows: read the requests and the family list again. */
    fun load() {
        viewModelScope.launch {
            try {
                val requests = Family.requests()
                val members = Family.members()
                _state.update { it.copy(requests = requests, members = members, myUid = Firebase.auth.currentUser?.uid) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not read the family", e)
                _state.update { it.copy(message = text(R.string.remote_failed, e.message ?: e.toString())) }
            }
        }
    }

    fun startApprove(request: Family.Request) = _state.update { it.copy(approving = request, message = null) }

    fun cancelApprove() = _state.update { it.copy(approving = null) }

    /** Adds them to the family with [name] (as the TV shows it). */
    fun approve(name: String) {
        val request = _state.value.approving ?: return
        _state.update { it.copy(approving = null) }
        write {
            Family.approve(request, name, colorIndex = _state.value.members.size)
            _state.update { it.copy(shareWith = request.email) }
        }
    }

    fun decline(request: Family.Request) = write { Family.decline(request.uid) }

    fun closeShareReminder() = _state.update { it.copy(shareWith = null) }

    fun startRemove(person: Family.Person) = _state.update { it.copy(removing = person, message = null) }

    fun cancelRemove() = _state.update { it.copy(removing = null) }

    fun remove() {
        val person = _state.value.removing ?: return
        _state.update { it.copy(removing = null) }
        write {
            Family.remove(person.uid)
            _state.update { it.copy(message = text(R.string.family_removed, person.name)) }
        }
    }

    /** One write, then the lists again. */
    private fun write(block: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                withTimeout(WRITE_TIMEOUT_MILLIS) { block() }
            } catch (e: TimeoutCancellationException) {
                _state.update { it.copy(message = text(R.string.remote_offline)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Family change failed", e)
                _state.update { it.copy(message = text(R.string.remote_failed, e.message ?: e.toString())) }
            }
            _state.update { it.copy(busy = false) }
            load()
        }
    }

    private fun text(id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    private companion object {
        const val TAG = "FamilyTvFamily"
        const val WRITE_TIMEOUT_MILLIS = 10_000L
    }
}
