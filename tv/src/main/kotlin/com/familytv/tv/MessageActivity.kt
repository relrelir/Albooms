package com.familytv.tv

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * The older way in for PC messages (`adb shell am start -n com.familytv.tv/.MessageActivity ...`).
 * It draws nothing: it passes the message on to [MessageOverlayService], which shows it as an
 * overlay that the remote cannot close, and closes at once. Prefer starting the service directly
 * (`am start-foreground-service`), which does not touch the app on screen at all.
 *
 * Only adb can open it: the manifest requires a permission that only the shell holds.
 */
class MessageActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MessageOverlayService.forward(this, intent)
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        MessageOverlayService.forward(this, intent)
        finish()
    }
}
