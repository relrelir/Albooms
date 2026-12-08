package com.familytv.shared

/** Collection and field names in Firestore, shared by both apps and matching firestore.rules. */
object FirestoreNames {
    const val FAMILY_CONFIG = "family/config"
    const val MEMBERS = "members"
    const val TVS = "tvs"
    const val PHOTOS = "photos"
    /** thumbs/{photoId}: the photo's small JPEG, apart from its record so reading every record stays small. */
    const val THUMBS = "thumbs"
    const val ALBUMS = "albums"
    /** joinRequests/{uid}: someone signed in who asks to join the family; the admin approves. */
    const val JOIN_REQUESTS = "joinRequests"
    /** pairing/{tvId}: the one-time code an unpaired TV shows as a QR. */
    const val PAIRING = "pairing"
    /** tvs/{tvId}/state/current: what the TV shows now. */
    const val STATE = "state"
    const val STATE_CURRENT = "current"
    /** tvs/{tvId}/commands/{id}: remote-control commands from the phones; the TV deletes each one. */
    const val COMMANDS = "commands"

    /** family/config */
    const val CONFIG_DRIVE_FOLDER_ID = "driveFolderId"

    /** members/{uid} */
    object Member {
        const val NAME = "name"
        const val EMAIL = "email"
        const val COLOR = "color"
        const val ROLE = "role"
        const val ROLE_ADMIN = "admin"
        const val ROLE_MEMBER = "member"
    }

    /** joinRequests/{uid} */
    object JoinRequest {
        const val NAME = "name"
        const val EMAIL = "email"
        const val CREATED_AT = "createdAt"
    }

    /** albums/{albumId}: a label on photos (photos.albumId), not a Drive folder. */
    object Album {
        const val NAME = "name"
        /** Only for an album the TV made from a Drive subfolder. */
        const val DRIVE_FOLDER_ID = "driveFolderId"
        const val COVER_PHOTO_ID = "coverPhotoId"
        const val CREATED_BY = "createdBy"
        /** As in firestore.rules. */
        const val MAX_NAME = 60
    }

    /** tvs/{tvId}; tvId is the TV's anonymous Firebase user ID. */
    object Tv {
        const val NAME = "name"
        const val PAIRED_BY = "pairedBy"
        const val PAIRED_AT = "pairedAt"
        /** The code from the QR the admin scanned; the rules check it against pairing/{tvId}. */
        const val PAIRING_CODE = "pairingCode"
        /** A phone shows "עכשיו בטלוויזיה" until then, so the TV reports every photo it shows. */
        const val VIEWER_UNTIL = "viewerUntil"
    }

    /** tvs/{tvId}/state/current */
    object State {
        const val CURRENT_PHOTO_ID = "currentPhotoId"
        const val ALBUM_ID = "albumId"
        const val PLAYING = "playing"
        const val INTERVAL_SEC = "intervalSec"
        const val ORDER = "order"
        const val UPDATED_AT = "updatedAt"
        const val ORDER_RANDOM = "random"
        /** By the date the photo was taken (or added), oldest first. */
        const val ORDER_DATE = "date"
        /**
         * Not an album document: "לפני X שנים היום", photos taken on today's date in earlier years.
         * Used as albumId in the state and in setAlbum. Firestore's own IDs never contain "~".
         */
        const val ALBUM_ON_THIS_DAY = "~onThisDay"
    }

    /** tvs/{tvId}/commands/{id} */
    object Command {
        const val TYPE = "type"
        const val PAYLOAD = "payload"
        const val CREATED_BY = "createdBy"
        const val CREATED_AT = "createdAt"
        const val NEXT = "next"
        const val PREV = "prev"
        const val PAUSE = "pause"
        const val PLAY = "play"
        /** payload: { albumId: id or null for all photos } */
        const val SET_ALBUM = "setAlbum"
        /** payload: { photoId } */
        const val SHOW_PHOTO = "showPhoto"
        /** payload: { intervalSec } */
        const val SET_INTERVAL = "setInterval"
        /** payload: { order: random or date } */
        const val SET_ORDER = "setOrder"

        const val PAYLOAD_ALBUM_ID = "albumId"
        const val PAYLOAD_PHOTO_ID = "photoId"
        const val PAYLOAD_INTERVAL_SEC = "intervalSec"
        const val PAYLOAD_ORDER = "order"
    }

    /** thumbs/{photoId}, written with the photo's record. */
    object Thumb {
        /** A small JPEG (about 320 pixels, 20KB), as bytes. */
        const val THUMB = "thumb"
        /** As in firestore.rules. */
        const val MAX_BYTES = 100 * 1024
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

        const val SOURCE_SHARE = "share"
        /** A file added to Drive without the app; the TV makes its record. */
        const val SOURCE_DRIVE = "drive"
    }
}
