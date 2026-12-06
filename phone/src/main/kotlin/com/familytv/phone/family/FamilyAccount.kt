package com.familytv.phone.family

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import com.familytv.phone.PhoneSettings
import com.familytv.phone.R
import com.familytv.shared.FirestoreNames
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import com.google.firebase.firestore.firestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

/**
 * The user's place in the family: signed in to Firebase with their Google account,
 * listed in members/ or not, and the family settings from family/config.
 */
class FamilyAccount(context: Context) {
    private val app = context.applicationContext
    private val settings = PhoneSettings(app)
    private val auth = Firebase.auth
    private val db = Firebase.firestore

    /** Signed in to Firebase; Firebase keeps this between runs. */
    val user: FirebaseUser? get() = auth.currentUser

    /**
     * Google's account chooser, then sign-in to Firebase with the chosen account.
     * Throws GetCredentialCancellationException if the user backs out.
     */
    suspend fun signInWithGoogle(activity: Activity): FirebaseUser {
        val option = GetSignInWithGoogleOption.Builder(app.getString(R.string.default_web_client_id)).build()
        val credential = CredentialManager.create(activity)
            .getCredential(activity, GetCredentialRequest(listOf(option)))
            .credential
        check(credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            "Unexpected sign-in answer: ${credential.type}"
        }
        val google = GoogleIdTokenCredential.createFrom(credential.data)
        val user = checkNotNull(auth.signInWithCredential(GoogleAuthProvider.getCredential(google.idToken, null)).await().user)
        Log.i(TAG, "Signed in to Firebase, uid ${user.uid}")
        settings.accountName = user.email ?: google.id
        return user
    }

    /**
     * Reads whether the user is in members/ (and the admin), and the family settings if so. Keeps them in
     * [PhoneSettings]. Needs the network; throws if Firestore cannot be reached.
     */
    suspend fun refresh(): Boolean {
        val uid = user?.uid ?: return false
        val record = db.document("${FirestoreNames.MEMBERS}/$uid").get().await()
        val member = record.exists()
        settings.isMember = member
        settings.isAdmin = record.getString(FirestoreNames.Member.ROLE) == FirestoreNames.Member.ROLE_ADMIN
        if (member) {
            db.document(FirestoreNames.FAMILY_CONFIG).get().await()
                .getString(FirestoreNames.CONFIG_DRIVE_FOLDER_ID)
                ?.let { settings.configFolderId = it }
        } else {
            // Not in the family list: ask the admin to add them (again each time, in case it was declined).
            try {
                user?.let { Family.askToJoin(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not send the request to join", e)
            }
        }
        Log.i(TAG, "Member: $member${if (settings.isAdmin) " (admin)" else ""}")
        return member
    }

    private companion object {
        const val TAG = "FamilyTvAccount"
    }
}
