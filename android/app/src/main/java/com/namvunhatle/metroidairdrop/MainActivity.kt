package com.namvunhatle.metroidairdrop

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.namvunhatle.metroidairdrop.ui.*
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var openFolderRequested by mutableStateOf(false)
    private var permsDirty by mutableIntStateOf(0)

    override fun onResume() {
        super.onResume()
        // permission grants happen in the system dialog or in App settings; read them again on return
        permsDirty++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Engine.init(this)
        openFolderRequested = intent?.getBooleanExtra(EXTRA_OPEN_FOLDER, false) == true
        setContent { AppTheme { Root() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_FOLDER, false)) openFolderRequested = true
    }

    override fun onStart() {
        super.onStart()
        Engine.recheck()
        Engine.refreshReceived()
        Engine.scanIfStale()
    }

    @Composable
    private fun Root() {
        val s by Engine.state.collectAsStateWithLifecycle()
        val t = UI.t
        val prefs = remember { getSharedPreferences("metroid", MODE_PRIVATE) }
        var onboarded by remember { mutableStateOf(prefs.getBoolean("onboarded", false)) }
        var pickFor by remember { mutableStateOf<Peer?>(null) }
        var confirmWifi by remember { mutableStateOf(false) }

        val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permsDirty++ }
        LaunchedEffect(onboarded) {
            if (onboarded) perms.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT))
        }

        if (!onboarded) {
            val granted = remember(permsDirty) {
                checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED &&
                    checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            }
            val notifGranted = remember(permsDirty) {
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            }
            Box(Modifier.fillMaxSize().background(t.background).systemBarsPadding()) {
                OnboardingScreen(
                    s = s,
                    bluetoothGranted = granted,
                    notificationsGranted = notifGranted,
                    onCheckAgain = { Engine.recheck() },
                    onRequestPermissions = {
                        perms.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT))
                    },
                    onContinue = {
                        prefs.edit().putBoolean("onboarded", true).apply()
                        onboarded = true
                    },
                )
            }
            return
        }

        LaunchedEffect(openFolderRequested) { if (openFolderRequested) { openFolder(); openFolderRequested = false } }

        val chooser = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val peer = pickFor; pickFor = null
            val data = r.data ?: return@rememberLauncherForActivityResult
            val uris = buildList {
                data.clipData?.let { c -> for (i in 0 until c.itemCount) add(c.getItemAt(i).uri) }
                data.data?.let { if (it !in this) add(it) }
            }
            if (peer != null && uris.isNotEmpty()) lifecycleScope.launch {
                val files = Engine.prepareFiles(uris)
                if (files.isNotEmpty()) Engine.send(peer, files)
            }
        }

        val actions = HomeActions(
            onToggle = { if (!s.modeOn && !s.wifiAck) confirmWifi = true else Engine.toggle() },
            onName = { Engine.setDeviceName(it) },
            onPeer = { p -> pickFor = p; chooser.launch(pickerIntent()) },
            onCancelSend = { Engine.cancelSend() },
            onRescan = { Engine.scan() },
            onOpen = { f -> lifecycleScope.launch { Engine.stageReceived(f.name)?.let { view(it, f.name) } } },
            onShare = { f -> lifecycleScope.launch { Engine.stageReceived(f.name)?.let { share(it, f.name) } } },
            onOpenFolder = { openFolder() },
            onAnswer = { Engine.answer(it) },
            onIdle = { Engine.setIdleMinutes(it) },
            onAutoTrust = { Engine.setAutoTrust(it) },
            onForget = { Engine.forgetTrusted() },
        )

        Box(Modifier.fillMaxSize().background(t.background).systemBarsPadding()) { HomeScreen(s, actions) }

        if (confirmWifi) {
            AlertDialog(
                onDismissRequest = { confirmWifi = false },
                containerColor = t.background,
                title = { Text("Turn Wi-Fi off?", style = Type.cardTitle, color = t.foreground) },
                text = {
                    Text(
                        "This phone's Wi-Fi chip can't do AirDrop and Wi-Fi at the same time. Wi-Fi is switched off while AirDrop is on, " +
                            "and it comes back when you turn AirDrop off.",
                        style = Type.body, color = t.mutedForeground,
                    )
                },
                confirmButton = { UButton("Turn on AirDrop", { Engine.ackWifi(); confirmWifi = false; Engine.turnOn() }) },
                dismissButton = { UButton("Cancel", { confirmWifi = false }, variant = BtnVariant.Outline) },
            )
        }
    }

    private fun pickerIntent() = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download"))
    }

    private fun mime(name: String) =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "*/*"

    private fun view(uri: Uri, name: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime(name)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
    }

    private fun share(uri: Uri, name: String) {
        runCatching {
            startActivity(Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType(mime(name)).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null,
            ))
        }
    }

    private fun openFolder() {
        val uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download/AirDrop")
        runCatching { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { runCatching { startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }

    companion object { const val EXTRA_OPEN_FOLDER = "open_folder" }
}
