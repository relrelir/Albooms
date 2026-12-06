package com.familytv.shared

/**
 * What the pairing QR on the TV holds: familytv://pair?tv={tvId}&code={one-time code}.
 * The TV builds it; the admin's phone reads it back.
 */
data class PairingLink(val tvId: String, val code: String) {

    override fun toString(): String = "$PREFIX$TV=$tvId&$CODE=$code"

    companion object {
        private const val PREFIX = "familytv://pair?"
        private const val TV = "tv"
        private const val CODE = "code"
        private val TV_ID = Regex("[A-Za-z0-9]{10,64}")
        private val CODE_VALUE = Regex("[A-Za-z0-9]{16,64}")

        /** Codes are valid for 15 minutes (firestore.rules); the TV shows a new one before that. */
        const val CODE_REFRESH_MINUTES = 10L
        const val CODE_LENGTH = 20

        /** Null when [text] is not a pairing QR of this app (some other QR code). */
        fun parse(text: String): PairingLink? {
            if (!text.startsWith(PREFIX)) return null
            val params = text.removePrefix(PREFIX).split('&').associate {
                it.substringBefore('=') to it.substringAfter('=', "")
            }
            val tvId = params[TV]?.takeIf(TV_ID::matches) ?: return null
            val code = params[CODE]?.takeIf(CODE_VALUE::matches) ?: return null
            return PairingLink(tvId, code)
        }
    }
}
