package com.familytv.phone.upload

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.familytv.phone.MainActivity
import com.familytv.phone.R

/** Notifications about sending photos: progress, the result, and problems that need the user. */
object UploadNotifications {
    private const val CHANNEL = "uploads"
    const val ID_PROGRESS = 1
    private const val ID_RESULT = 2

    fun progress(context: Context, done: Int, total: Int): Notification {
        ensureChannel(context)
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(context.getString(R.string.notify_sending_title))
            .setContentText(context.getString(R.string.notify_sending_text, done + 1, total))
            .setProgress(total, done, false)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openApp(context))
            .build()
    }

    fun showProgress(context: Context, done: Int, total: Int) = notify(context, ID_PROGRESS, progress(context, done, total))

    fun finished(context: Context, sent: Int, failed: Int) {
        cancelProgress(context)
        if (sent == 0 && failed == 0) return
        val text = when {
            failed == 0 -> context.resources.getQuantityString(R.plurals.notify_sent, sent, sent)
            else -> context.getString(R.string.notify_sent_some_failed, sent, failed)
        }
        result(context, android.R.drawable.stat_sys_upload_done, text)
    }

    fun needsSignIn(context: Context) {
        cancelProgress(context)
        result(context, android.R.drawable.stat_notify_error, context.getString(R.string.notify_sign_in))
    }

    fun noFolderAccess(context: Context) {
        cancelProgress(context)
        result(context, android.R.drawable.stat_notify_error, context.getString(R.string.notify_no_folder))
    }

    fun cancelProgress(context: Context) = NotificationManagerCompat.from(context).cancel(ID_PROGRESS)

    private fun result(context: Context, icon: Int, text: String) {
        ensureChannel(context)
        notify(
            context,
            ID_RESULT,
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(icon)
                .setContentTitle(context.getString(R.string.app_name))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(openApp(context))
                .build(),
        )
    }

    private fun notify(context: Context, id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        NotificationManagerCompat.from(context).notify(id, notification)
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                context.getString(R.string.notify_channel),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }
}
