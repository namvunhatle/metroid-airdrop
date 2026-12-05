package com.namvunhatle.metroidairdrop

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class ModeTileService : TileService() {
    private var job: Job? = null
    private val scope = CoroutineScope(Dispatchers.Main)

    override fun onStartListening() {
        Engine.init(this)
        job = scope.launch { Engine.state.collect { render(it) } }
        scope.launch { Engine.syncFromDevice() }
    }

    override fun onStopListening() { job?.cancel() }

    private fun render(s: UiState) {
        val t = qsTile ?: return
        t.icon = Icon.createWithResource(this, R.drawable.ic_tile)
        t.label = "AirDrop"
        t.state = if (s.modeOn || s.busy != null) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.subtitle = when {
            s.busy != null -> "Working…"
            s.modeOn -> "On · Wi-Fi off"
            else -> "Off"
        }
        t.updateTile()
    }

    override fun onClick() {
        Engine.init(this)
        val st = Engine.state.value
        // The first time, the user must see the "Wi-Fi will be turned off" confirmation, which lives in the app.
        if (!st.modeOn && !st.wifiAck) {
            val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
            else @Suppress("DEPRECATION") startActivityAndCollapse(i)
            return
        }
        Engine.toggle()
    }
}
