package com.namvunhatle.metroidairdrop

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

object Notifier {
    const val CH_MODE = "mode"
    const val CH_INCOMING = "incoming"
    const val CH_INFO = "info"
    const val ID_MODE = 1
    const val ID_INCOMING = 2
    const val ID_RECEIVED = 3
    const val ID_INFO = 4

    fun ensureChannels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_MODE, "AirDrop is on", NotificationManager.IMPORTANCE_LOW))
        // HIGH = heads-up banner, so a request is seen even when the app is closed
        nm.createNotificationChannel(NotificationChannel(CH_INCOMING, "Incoming requests", NotificationManager.IMPORTANCE_HIGH).apply {
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        })
        nm.createNotificationChannel(NotificationChannel(CH_INFO, "Transfers", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun open(c: Context, extra: String? = null) =
        PendingIntent.getActivity(
            c, if (extra == null) 0 else 1,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK).apply { if (extra != null) putExtra(extra, true) },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun action(c: Context, label: String, a: String, code: Int) =
        Notification.Action.Builder(
            null, label,
            PendingIntent.getBroadcast(c, code, Intent(c, ActionReceiver::class.java).setAction(a).setPackage(c.packageName), PendingIntent.FLAG_IMMUTABLE),
        ).setAuthenticationRequired(false).build() // works from the lock screen too

    fun modeNotification(c: Context, s: UiState? = null): Notification {
        val idle = if (s != null && s.idleMin > 0) " · off after ${s.idleMin} min idle" else ""
        return Notification.Builder(c, CH_MODE)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("AirDrop is on · Wi-Fi off")
            .setContentText("Visible as ${s?.deviceName ?: "this phone"}$idle")
            .setContentIntent(open(c))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(action(c, "Turn off", ActionReceiver.OFF, 10))
            .build()
    }

    fun updateMode(c: Context, s: UiState) {
        c.getSystemService(NotificationManager::class.java).notify(ID_MODE, modeNotification(c, s))
    }

    fun incoming(c: Context, i: Incoming) {
        val what = when {
            i.files.size == 1 -> "1 file"
            i.files.isEmpty() -> "files"
            else -> "${i.files.size} files"
        }
        val size = if (i.totalBytes > 0) " · ${Engine.fmtBytes(i.totalBytes)}" else ""
        c.getSystemService(NotificationManager::class.java).notify(
            ID_INCOMING,
            Notification.Builder(c, CH_INCOMING)
                .setSmallIcon(R.drawable.ic_tile)
                .setContentTitle("${i.sender} wants to send $what$size")
                .setContentText(i.files.take(3).joinToString(", ").ifBlank { "AirDrop request" })
                .setContentIntent(open(c))
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(action(c, "Accept", ActionReceiver.ACCEPT, 11))
                .addAction(action(c, "Decline", ActionReceiver.DECLINE, 12))
                .setAutoCancel(true)
                .build(),
        )
    }

    fun received(c: Context, names: List<String>) {
        val title = if (names.size == 1) "Received ${names[0]}" else "Received ${names.size} files"
        c.getSystemService(NotificationManager::class.java).notify(
            ID_RECEIVED,
            Notification.Builder(c, CH_INFO).setSmallIcon(R.drawable.ic_tile)
                .setContentTitle(title).setContentText("Saved to Download/AirDrop")
                .setContentIntent(open(c, MainActivity.EXTRA_OPEN_FOLDER)).setAutoCancel(true).build(),
        )
    }

    fun info(c: Context, title: String, text: String) {
        c.getSystemService(NotificationManager::class.java).notify(
            ID_INFO,
            Notification.Builder(c, CH_INFO).setSmallIcon(R.drawable.ic_tile)
                .setContentTitle(title).setContentText(text).setContentIntent(open(c)).setAutoCancel(true).build(),
        )
    }

    fun cancelIncoming(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(ID_INCOMING)
}
