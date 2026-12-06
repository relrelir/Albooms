package com.familytv.shared

/** Collection and field names in Firestore, shared by both apps and matching firestore.rules. */
object FirestoreNames {
    const val FAMILY_CONFIG = "family/config"
    const val MEMBERS = "members"
    const val TVS = "tvs"
    const val PHOTOS = "photos"
    /** pairing/{tvId}: the one-time code an unpaired TV shows as a QR. */
    const val PAIRING = "pairing"

    /** family/config */
    const val CONFIG_DRIVE_FOLDER_ID = "driveFolderId"

    /** members/{uid} */
    object Member {
        const val NAME = "name"
        const val ROLE = "role"
        const val ROLE_ADMIN = "admin"
    }

    /** tvs/{tvId}; tvId is the TV's anonymous Firebase user ID. */
    object Tv {
        const val NAME = "name"
        const val PAIRED_BY = "pairedBy"
        const val PAIRED_AT = "pairedAt"
        /** The code from the QR the admin scanned; the rules check it against pairing/{tvId}. */
        const val PAIRING_CODE = "pairingCode"
    }

    /** pairing/{tvId} */
    object Pairing {
        const val CODE = "code"
        const val CREATED_AT = "createdAt"
    }

    /** photos/{driveFileId} */
    object Photo {
        const val ALBUM_ID = "albumId"
        const val UPLOADER_UID = "uploaderUid"
        const val TAKEN_AT = "takenAt"
        const val UPLOADED_AT = "uploadedAt"
        /** Server time of the last change. The TV listens for records newer than the last one it saw. */
        const val UPDATED_AT = "updatedAt"
        const val WIDTH = "width"
        const val HEIGHT = "height"
        const val HIDDEN = "hidden"
        const val SOURCE = "source"
        const val SOURCE_HASH = "sourceHash"
        /** A small JPEG (about 320 pixels, 20KB), as bytes. */
        const val THUMB = "thumb"

        const val SOURCE_SHARE = "share"
    }
}
