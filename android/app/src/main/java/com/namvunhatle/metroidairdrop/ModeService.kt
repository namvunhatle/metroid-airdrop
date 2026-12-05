package com.namvunhatle.metroidairdrop

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/** Foreground service: keeps the process (and so the crash/exit restore logic) alive while AirDrop mode is on. */
class ModeService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Notifier.ensureChannels(this)
        startForeground(Notifier.ID_MODE, Notifier.modeNotification(this, Engine.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) { /* keep running: mode stays on until the user turns it off */ }

    companion object {
        fun start(c: Context) { runCatching { c.startForegroundService(Intent(c, ModeService::class.java)) } }
        fun stop(c: Context) { c.stopService(Intent(c, ModeService::class.java)) }
    }
}
