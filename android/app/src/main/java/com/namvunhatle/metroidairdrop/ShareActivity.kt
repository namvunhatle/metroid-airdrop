package com.namvunhatle.metroidairdrop

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.namvunhatle.metroidairdrop.ui.*
import java.io.File

/** Share-sheet target ("Metroid AirDrop"): turns AirDrop on if needed, lists nearby devices, sends. */
class ShareActivity : ComponentActivity() {
    private var uris: List<Uri> = emptyList()

    @Suppress("DEPRECATION")
    private fun parse(i: Intent): List<Uri> = when (i.action) {
        Intent.ACTION_SEND -> listOfNotNull(i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        else -> emptyList()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Engine.init(this)
        uris = parse(intent)
        setContent { AppTheme { Sheet() } }
    }

    @Composable
    private fun Sheet() {
        val s by Engine.state.collectAsStateWithLifecycle()
        var files by remember { mutableStateOf<List<File>?>(null) }
        var askedPerms by remember { mutableStateOf(false) }
        var started by remember { mutableStateOf(false) }
        val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { askedPerms = true }

        LaunchedEffect(Unit) {
            files = Engine.prepareFiles(uris)  // copy now: the uri grant only lasts while this sheet is open
            perms.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT))
        }
        // Switch the mode on once permissions are settled and the user has seen the Wi-Fi notice (first time only).
        LaunchedEffect(askedPerms, s.polled, s.wifiAck, s.modeOn, files) {
            if (askedPerms && s.polled && files != null && files!!.isNotEmpty() && !s.modeOn && s.busy == null && s.wifiAck && !started) {
                started = true
                Engine.turnOn(fromShare = true)
            }
        }
        LaunchedEffect(s.modeOn, files) { if (s.modeOn && files != null) Engine.scanIfStale() }

        val needsConfirm = askedPerms && s.polled && !s.modeOn && !s.wifiAck && s.busy == null && files?.isNotEmpty() == true
        ShareSheet(
            s, files?.map { it.name }, files?.sumOf { it.length() } ?: 0L, needsConfirm,
            ShareActions(
                onConfirmWifi = { Engine.ackWifi() },
                onPeer = { p -> files?.let { Engine.send(p, it) } },
                onCancelSend = { Engine.cancelSend() },
                onRescan = { Engine.scan() },
                onClose = { finish() },
                onTurnOffAndClose = { Engine.turnOff(); finish() },
            ),
        )
    }
}
