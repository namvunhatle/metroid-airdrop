package com.namvunhatle.metroidairdrop

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Foreground service: keeps the process (and so the crash/exit restore logic) alive while AirDrop mode is on. */
class ModeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Notifier.ensureChannels(this)
        startForeground(Notifier.ID_MODE, Notifier.modeNotification(this, Engine.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (intent == null) {
            // Restarted by the system after the process died. Application.onCreate has already
            // called Engine.init -> syncFromDevice, which reconciles the half-on state; if the
            // mode turns out to be off, drop this stale service again.
            scope.launch {
                Engine.state.first { it.polled }
                if (!Engine.state.value.modeOn) stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) { /* keep running: mode stays on until the user turns it off */ }

    companion object {
        fun start(c: Context) { runCatching { c.startForegroundService(Intent(c, ModeService::class.java)) } }
        fun stop(c: Context) { c.stopService(Intent(c, ModeService::class.java)) }
    }
}
