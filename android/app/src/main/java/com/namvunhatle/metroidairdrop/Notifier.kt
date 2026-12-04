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
    const val ID_MODE = 1
    const val ID_INCOMING = 2
    const val ID_RECEIVED = 3

    fun ensureChannels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_MODE, "AirDrop mode", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_INCOMING, "Incoming files", NotificationManager.IMPORTANCE_HIGH))
    }

    private fun open(c: Context) =
        PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)

    private fun action(c: Context, a: String, code: Int) =
        PendingIntent.getBroadcast(c, code, Intent(c, ActionReceiver::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)

    fun modeNotification(c: Context): Notification =
        Notification.Builder(c, CH_MODE)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("AirDrop mode is on")
            .setContentText("Wi-Fi is off while AirDrop is on")
            .setContentIntent(open(c))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Turn off", action(c, ActionReceiver.OFF, 10)).build())
            .build()

    fun incoming(c: Context, i: Incoming) {
        val nm = c.getSystemService(NotificationManager::class.java)
        val what = if (i.files.size == 1) i.files[0] else "${i.files.size} files"
        nm.notify(
            ID_INCOMING,
            Notification.Builder(c, CH_INCOMING)
                .setSmallIcon(R.drawable.ic_tile)
                .setContentTitle("${i.sender} wants to send $what")
                .setContentText("Tap to review")
                .setContentIntent(open(c))
                .setCategory(Notification.CATEGORY_MESSAGE)
                .addAction(Notification.Action.Builder(null, "Accept", action(c, ActionReceiver.ACCEPT, 11)).build())
                .addAction(Notification.Action.Builder(null, "Decline", action(c, ActionReceiver.DECLINE, 12)).build())
                .setAutoCancel(true)
                .build(),
        )
    }

    fun received(c: Context, name: String) {
        c.getSystemService(NotificationManager::class.java).notify(
            ID_RECEIVED,
            Notification.Builder(c, CH_INCOMING).setSmallIcon(R.drawable.ic_tile)
                .setContentTitle("Received $name").setContentText("Saved in Downloads/AirDrop")
                .setContentIntent(open(c)).setAutoCancel(true).build(),
        )
    }

    fun cancelIncoming(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(ID_INCOMING)
}
