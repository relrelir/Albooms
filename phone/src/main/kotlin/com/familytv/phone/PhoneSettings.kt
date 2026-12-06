package com.familytv.phone

import android.content.Context
import androidx.core.content.edit

/** Small settings kept on the phone. */
class PhoneSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** True once the user approved Drive access on this phone. The Firebase sign-in is kept by Firebase. */
    var signedIn: Boolean
        get() = prefs.getBoolean(KEY_SIGNED_IN, false)
        set(value) = prefs.edit { putBoolean(KEY_SIGNED_IN, value) }

    /** The Google account signed in to Firebase; Drive access is asked for the same account. */
    var accountName: String?
        get() = prefs.getString(KEY_ACCOUNT, null)
        set(value) = prefs.edit { putString(KEY_ACCOUNT, value) }

    /** Whether members/{uid} existed at the last check; null before the first check. */
    var isMember: Boolean?
        get() = if (prefs.contains(KEY_MEMBER)) prefs.getBoolean(KEY_MEMBER, false) else null
        set(value) = prefs.edit { if (value == null) remove(KEY_MEMBER) else putBoolean(KEY_MEMBER, value) }

    /** The user is the family admin (members/{uid}.role), as of the last check. */
    var isAdmin: Boolean
        get() = prefs.getBoolean(KEY_ADMIN, false)
        set(value) = prefs.edit { putBoolean(KEY_ADMIN, value) }

    /** The family folder ID from family/config in Firestore, once read. */
    var configFolderId: String?
        get() = prefs.getString(KEY_CONFIG_FOLDER, null)
        set(value) = prefs.edit { putString(KEY_CONFIG_FOLDER, value) }

    /** The album chosen the last time photos were sent: the share screen offers it again. */
    var lastAlbumId: String?
        get() = prefs.getString(KEY_LAST_ALBUM, null)
        set(value) = prefs.edit { putString(KEY_LAST_ALBUM, value) }

    /** The TV the remote control works on, when the family has more than one. */
    var tvId: String?
        get() = prefs.getString(KEY_TV, null)
        set(value) = prefs.edit { putString(KEY_TV, value) }

    /** The family folder in Drive: from Firestore, or the one built in from local.properties until then. */
    val driveFolderId: String? get() = configFolderId ?: BuildConfig.DRIVE_FOLDER_ID.ifEmpty { null }

    private companion object {
        const val KEY_ACCOUNT = "account"
        const val KEY_SIGNED_IN = "signed_in"
        const val KEY_MEMBER = "member"
        const val KEY_ADMIN = "admin"
        const val KEY_CONFIG_FOLDER = "config_folder"
        const val KEY_TV = "tv"
        const val KEY_LAST_ALBUM = "last_album"
    }
}
