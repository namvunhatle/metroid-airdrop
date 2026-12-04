package com.namvunhatle.metroidairdrop

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.namvunhatle.metroidairdrop.ui.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Engine.init(this)
        setContent { AppTheme { Root() } }
    }

    override fun onStart() {
        super.onStart()
        Engine.recheck()
        Engine.refreshReceived()
    }

    private fun name(uri: Uri): String = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: uri.lastPathSegment ?: "file"

    @Composable
    private fun Root() {
        val s by Engine.state.collectAsStateWithLifecycle()
        var tab by remember { mutableIntStateOf(0) }
        var picked by remember { mutableStateOf<List<Pair<Uri, String>>>(emptyList()) }
        var selected by remember { mutableStateOf<Peer?>(null) }
        val t = UI.t

        val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
        LaunchedEffect(Unit) {
            perms.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT))
        }
        val chooser = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            picked = uris.map { it to name(it) }
        }

        Column(Modifier.fillMaxSize().background(t.background).systemBarsPadding()) {
            Box(Modifier.weight(1f)) {
                when (tab) {
                    0 -> HomeScreen(s, onToggle = { Engine.toggle() }, onName = { Engine.setDeviceName(it) })
                    1 -> SendScreen(
                        s, picked, selected,
                        onPick = { chooser.launch(arrayOf("*/*")) },
                        onSelect = { selected = it }, onScan = { Engine.scan() },
                        onSend = { Engine.send(selected, picked.map { it.first }) },
                        onCancel = { Engine.cancelSend() }, onClear = { Engine.clearSend() },
                    )
                    else -> ReceiveScreen(
                        s, onMode = { Engine.setReceiveMode(it) }, onMinutes = { Engine.setAutoMinutes(it) },
                        onAnswer = { Engine.answer(it) }, onOpenFolder = { openFolder() },
                    )
                }
            }
            USeparator()
            Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Home", "Send", "Receive").forEachIndexed { i, label ->
                    val on = tab == i
                    Box(
                        Modifier.weight(1f).heightIn(min = 44.dp).clickable { tab = i },
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(label, style = if (on) Type.bodyMedium else Type.body, color = if (on) t.foreground else t.mutedForeground)
                            Spacer(Modifier.height(4.dp))
                            Box(Modifier.width(20.dp).height(2.dp).background(if (on) t.primary else t.background))
                        }
                    }
                }
            }
        }

        val inc = s.incoming
        if (inc != null && inc.needsAnswer && tab != 2) {
            AlertDialog(
                onDismissRequest = {},
                containerColor = t.background,
                title = { Text("${inc.sender} wants to send", style = Type.cardTitle, color = t.foreground) },
                text = {
                    Text(
                        (if (inc.files.size == 1) inc.files[0] else "${inc.files.size} files") + if (inc.totalBytes > 0) " · ${fmtSize(inc.totalBytes)}" else "",
                        style = Type.body, color = t.mutedForeground,
                    )
                },
                confirmButton = { UButton("Accept", { Engine.answer(true) }) },
                dismissButton = { UButton("Decline", { Engine.answer(false) }, variant = BtnVariant.Outline) },
            )
        }
    }

    private fun openFolder() {
        val uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download/AirDrop")
        runCatching { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { runCatching { startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }
}
