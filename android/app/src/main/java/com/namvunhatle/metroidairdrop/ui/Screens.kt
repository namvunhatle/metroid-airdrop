package com.namvunhatle.metroidairdrop.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.namvunhatle.metroidairdrop.*
import java.text.DateFormat
import java.util.Date

@Composable
fun HomeScreen(s: UiState, onToggle: () -> Unit, onName: (String) -> Unit) {
    val t = UI.t
    var name by remember(s.deviceName) { mutableStateOf(s.deviceName) }
    val canToggle = s.busy == null && (s.modeOn || s.compat.ok || !s.compat.checked)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Metroid AirDrop", style = Type.title, color = t.foreground)
                Text("AirDrop between this phone and Apple devices", style = Type.body, color = t.mutedForeground)
            }
        }
        if (s.error != null) item { UAlert("Something went wrong", s.error, destructive = true) }
        if (s.compat.checked && !s.compat.ok && s.compat.message.isNotBlank() && s.error != s.compat.message)
            item { UAlert("Can't turn AirDrop on", s.compat.message, destructive = true) }
        item {
            UCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("AirDrop mode", style = Type.cardTitle, color = t.foreground)
                        Text(
                            when {
                                s.busy != null -> s.busy
                                s.modeOn -> "On · Wi-Fi is off"
                                else -> "Off · Wi-Fi works normally"
                            },
                            style = Type.small, color = t.mutedForeground,
                        )
                    }
                    USwitch(s.modeOn || s.busy?.startsWith("Turning AirDrop") == true || s.busy?.startsWith("Turning Wi") == true || s.busy?.startsWith("Installing") == true, { onToggle() }, enabled = canToggle)
                }
                UAlert("Wi-Fi will be turned off while AirDrop is on", "This phone's Wi-Fi chip cannot do both at once. Turning AirDrop off restores the original driver and reconnects Wi-Fi.")
            }
        }
        item {
            UCard {
                CardTitle("Status")
                StatusRow("Root", when (s.rootState) { true -> "Granted"; false -> "Denied"; null -> "Not checked" }, s.rootState)
                StatusRow("Driver", when (s.driver) { "awdl" -> "AWDL module"; "stock" -> "Original"; "none" -> "Not loaded"; else -> "Unknown" }, s.driver == "awdl")
                StatusRow("awdlmon0", s.mon, s.mon == "up")
                StatusRow("awdl0 / owly", if (s.tap == "up" && s.owly) "Running" else "Stopped", s.tap == "up" && s.owly)
                StatusRow("Peers in range", if (s.modeOn) s.awdlPeers.size.toString() else "–")
                if (s.compat.checked && s.compat.kernel.isNotBlank()) StatusRow("Kernel", s.compat.kernel.take(34), s.compat.ok)
            }
        }
        item {
            UCard {
                CardTitle("Display name", "Shown to other devices. Applies the next time AirDrop is switched on.")
                UInput(name, { name = it }, enabled = !s.modeOn)
                if (name != s.deviceName) UButton("Save", { onName(name) }, variant = BtnVariant.Outline, enabled = !s.modeOn)
            }
        }
        item {
            var open by remember { mutableStateOf(false) }
            UCard {
                Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
                    Text("Activity log", style = Type.cardTitle, color = t.foreground, modifier = Modifier.weight(1f))
                    Text(if (open) "Hide" else "Show", style = Type.small, color = t.mutedForeground)
                }
                if (open) {
                    Text("Bluetooth beacon: ${s.bleStatus.ifBlank { "idle" }}", style = Type.small, color = t.mutedForeground)
                    Text(s.log.joinToString("\n").ifBlank { "Nothing yet." }, style = Type.mono, color = t.mutedForeground)
                }
            }
        }
    }
}

@Composable
fun SendScreen(s: UiState, picked: List<Pair<Uri, String>>, selected: Peer?, onPick: () -> Unit, onSelect: (Peer?) -> Unit, onScan: () -> Unit, onSend: () -> Unit, onCancel: () -> Unit, onClear: () -> Unit) {
    val t = UI.t
    val sending = s.send.phase == SendUi.Phase.SENDING || s.send.phase == SendUi.Phase.PREPARING
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Send", style = Type.title, color = t.foreground) }
        if (!s.modeOn) item { UAlert("AirDrop mode is off", "Turn it on from the Home tab to find nearby devices and send files.") }
        item {
            UCard {
                CardTitle("Files", if (picked.isEmpty()) "Choose what you want to send." else "${picked.size} selected")
                picked.forEach { (_, n) -> Text(n, style = Type.body, color = t.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                UButton(if (picked.isEmpty()) "Choose files" else "Change files", onPick, variant = BtnVariant.Outline, enabled = !sending)
            }
        }
        item {
            UCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { CardTitle("Nearby devices", "Open AirDrop on the other device and set it to Everyone.") }
                }
                if (s.nearby.isEmpty()) Text(
                    when { s.scanning -> "Searching…"; s.scannedOnce -> "No devices found. Make sure the other device is awake, unlocked, with AirDrop set to Everyone (10 minutes), then scan again."; else -> "Scan to look for devices." },
                    style = Type.body, color = t.mutedForeground,
                )
                s.nearby.forEach { p ->
                    val on = selected?.id == p.id
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).border(1.dp, if (on) t.primary else t.border, RoundedCornerShape(8.dp))
                            .background(if (on) t.muted else t.card).clickable(enabled = !sending) { onSelect(if (on) null else p) }.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(p.title)
                        Column(Modifier.weight(1f)) {
                            Text(p.title, style = Type.bodyMedium, color = t.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(p.subtitle.ifBlank { "AirDrop" }, style = Type.small, color = t.mutedForeground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (on) UBadge("Selected", "default")
                    }
                }
                if (s.scanning) UProgress(null)
                UButton(if (s.scanning) "Scanning…" else if (s.scannedOnce) "Scan again" else "Scan", onScan, variant = BtnVariant.Outline, enabled = s.modeOn && !s.scanning && !sending)
            }
        }
        item {
            UCard {
                when (s.send.phase) {
                    SendUi.Phase.IDLE -> {
                        UButton("Send${selected?.let { " to ${it.title}" } ?: ""}", onSend, Modifier.fillMaxWidth(), enabled = s.modeOn && picked.isNotEmpty() && selected != null && !s.scanning)
                        if (selected == null && picked.isNotEmpty()) Text("Select a device first.", style = Type.small, color = t.mutedForeground)
                    }
                    SendUi.Phase.PREPARING, SendUi.Phase.SENDING -> {
                        CardTitle(if (s.send.phase == SendUi.Phase.PREPARING) "Preparing" else "Sending", "${s.send.elapsedS}s elapsed · ~200 KB/s typical")
                        UProgress(s.send.progress)
                        Text(s.send.message, style = Type.small, color = t.mutedForeground, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        UButton("Cancel", onCancel, Modifier.fillMaxWidth(), variant = BtnVariant.Outline)
                    }
                    SendUi.Phase.DONE -> {
                        UAlert("Sent", s.send.message)
                        UButton("Done", onClear, Modifier.fillMaxWidth(), variant = BtnVariant.Outline)
                    }
                    SendUi.Phase.FAILED -> {
                        UAlert("Couldn't send", s.send.message, destructive = true)
                        UButton("Dismiss", onClear, Modifier.fillMaxWidth(), variant = BtnVariant.Outline)
                    }
                }
                if (s.bleStatus.isNotBlank() && s.bleStatus != "not started") Text("Bluetooth beacon: ${s.bleStatus}", style = Type.small, color = t.mutedForeground)
            }
        }
    }
}

@Composable
fun ReceiveScreen(s: UiState, onMode: (ReceiveMode) -> Unit, onMinutes: (Int) -> Unit, onAnswer: (Boolean) -> Unit, onOpenFolder: () -> Unit) {
    val t = UI.t
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Receive", style = Type.title, color = t.foreground) }
        if (!s.modeOn) item { UAlert("AirDrop mode is off", "Turn it on from the Home tab to receive files. Your choice below is applied when it starts.") }
        item {
            UCard {
                CardTitle("Receive mode", "Who can send files to this phone.")
                Segmented(ReceiveMode.values().map { it.label }, s.rxMode.ordinal, onSelect = { onMode(ReceiveMode.values()[it]) })
                if (s.rxMode == ReceiveMode.AUTO) {
                    Text("Accept automatically for", style = Type.small, color = t.mutedForeground)
                    val opts = listOf(5, 10, 30)
                    Segmented(opts.map { "$it min" }, opts.indexOf(s.autoMinutes).coerceAtLeast(0), onSelect = { onMinutes(opts[it]) })
                    if (s.modeOn && s.autoLeftS > 0) Text("${s.autoLeftS / 60}:${"%02d".format(s.autoLeftS % 60)} left, then back to Ask.", style = Type.small, color = t.mutedForeground)
                }
                Text(
                    when (s.rxMode) { ReceiveMode.OFF -> "Nobody can send to this phone."; ReceiveMode.ASK -> "You'll be asked to accept each transfer."; ReceiveMode.AUTO -> "Transfers are accepted without asking." },
                    style = Type.small, color = t.mutedForeground,
                )
            }
        }
        val inc = s.incoming
        if (inc != null) item {
            UCard {
                CardTitle(if (inc.needsAnswer) "Incoming" else "Receiving", "${inc.sender} wants to send")
                inc.files.take(5).forEach { Text(it, style = Type.body, color = t.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (inc.files.size > 5) Text("+${inc.files.size - 5} more", style = Type.small, color = t.mutedForeground)
                if (inc.totalBytes > 0) Text(fmtSize(inc.totalBytes), style = Type.small, color = t.mutedForeground)
                if (inc.needsAnswer) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    UButton("Decline", { onAnswer(false) }, Modifier.weight(1f), BtnVariant.Outline)
                    UButton("Accept", { onAnswer(true) }, Modifier.weight(1f))
                } else UProgress(s.rxProgress)
            }
        }
        item {
            UCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { CardTitle("Received files", "Saved in Downloads/AirDrop") }
                    UButton("Open", onOpenFolder, variant = BtnVariant.Ghost)
                }
                if (s.received.isEmpty()) Text("Nothing received yet.", style = Type.body, color = t.mutedForeground)
                s.received.take(30).forEachIndexed { i, f ->
                    if (i > 0) USeparator()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(f.name, style = Type.bodyMedium, color = t.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${fmtSize(f.size)} · ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(f.timeMs))}", style = Type.small, color = t.mutedForeground)
                        }
                    }
                }
            }
        }
    }
}

fun fmtSize(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / 1073741824.0)
    b >= 1L shl 20 -> "%.1f MB".format(b / 1048576.0)
    b >= 1L shl 10 -> "%.0f KB".format(b / 1024.0)
    else -> "$b B"
}
