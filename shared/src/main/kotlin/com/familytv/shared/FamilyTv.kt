package com.familytv.shared

/** Constants shared by the phone and TV apps. */
object FamilyTv {
    /** Name of the family folder in Google Drive. */
    const val DRIVE_FOLDER_NAME = "טלוויזיה משפחתית"

    /** Default time each photo stays on screen. */
    const val DEFAULT_INTERVAL_SEC = 10

    /** The times a phone can choose from. */
    val INTERVAL_CHOICES_SEC = listOf(5, 10, 15, 30, 60)

    /** Longest side, in pixels, of a photo after the phone shrinks it. */
    const val MAX_UPLOAD_SIDE_PX = 2560

    /** JPEG quality used when the phone re-encodes a photo. */
    const val UPLOAD_JPEG_QUALITY = 85

    /** Shown on both apps until the real screens exist. */
    const val BUILD_STAGE = 8

    /** How often the TV re-reads the Drive folder, to pick up files added without the app. */
    const val DRIVE_SYNC_INTERVAL_MIN = 30

    /** Disk space the TV may use for cached photos. Oldest-used photos are dropped first. */
    const val TV_CACHE_MAX_MB = 500
}
