package com.namvunhatle.metroidairdrop.ui

import android.text.format.DateUtils
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.namvunhatle.metroidairdrop.*

data class HomeActions(
    val onToggle: () -> Unit,
    val onName: (String) -> Unit,
    val onPeer: (Peer) -> Unit,
    val onCancelSend: () -> Unit,
    val onRescan: () -> Unit,
    val onOpen: (ReceivedFile) -> Unit,
    val onShare: (ReceivedFile) -> Unit,
    val onOpenFolder: () -> Unit,
    val onAnswer: (Boolean) -> Unit,
    val onIdle: (Int) -> Unit,
    val onAutoTrust: (Boolean) -> Unit,
    val onForget: () -> Unit,
)

@Composable
fun HomeScreen(s: UiState, a: HomeActions) {
    val t = UI.t
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { SwitchCard(s, a) }
        if (s.error != null) item { UAlert("Something went wrong", s.error, destructive = true) }
        else if (s.compat.checked && !s.compat.ok && s.compat.message.isNotBlank()) item { UAlert("AirDrop can't be turned on", s.compat.message, destructive = true) }
        val inc = s.incoming
        if (inc != null) item { IncomingCard(inc, s.rxProgress, a.onAnswer) }
        item { NearbySection(s, a) }
        item { ReceivedSection(s, a) }
        item { DiagnosticsSection(s, a) }
    }
}

@Composable
private fun SwitchCard(s: UiState, a: HomeActions) {
    val t = UI.t
    var editing by remember { mutableStateOf(false) }
    var draft by remember(s.deviceName) { mutableStateOf(s.deviceName) }
    val canToggle = s.polled && s.busy == null && (s.modeOn || s.compat.ok || !s.compat.checked)
    UCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("AirDrop", style = Type.title, color = t.foreground)
                if (!s.polled) Skeleton(width = 140.dp, height = 14.dp, modifier = Modifier.padding(top = 3.dp))
                else Text(
                    when {
                        s.busy != null -> s.busy
                        s.modeOn -> "On · Wi-Fi is off"
                        else -> "Off · Wi-Fi works normally"
                    },
                    style = Type.body, color = t.mutedForeground,
                )
            }
            Box(Modifier.size(64.dp, 48.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.scale(1.25f)) { USwitch(s.modeOn || (s.busy != null && !s.modeOn && s.busy.startsWith("Restoring").not()), { a.onToggle() }, enabled = canToggle) }
            }
        }
        if (s.busy != null) UProgress(null)
        if (!editing) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 40.dp).clip(RoundedCornerShape(6.dp)).clickable { draft = s.deviceName; editing = true },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Visible as", style = Type.body, color = t.mutedForeground)
                Text(s.deviceName, style = Type.bodyMedium, color = t.foreground, textDecoration = TextDecoration.Underline, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                UInput(draft, { draft = it }, Modifier.weight(1f))
                UButton("Save", { a.onName(draft); editing = false })
                UButton("Cancel", { editing = false }, variant = BtnVariant.Ghost)
            }
            if (s.modeOn) Text("The new name is used the next time AirDrop is turned on.", style = Type.small, color = t.mutedForeground)
        }
    }
}

@Composable
private fun IncomingCard(inc: Incoming, progress: Float?, onAnswer: (Boolean) -> Unit) {
    val t = UI.t
    UCard {
        val what = if (inc.files.size == 1) inc.files[0] else "${inc.files.size} files"
        CardTitle("${inc.sender} wants to send $what", listOfNotNull(inc.model, if (inc.totalBytes > 0) fmtSize(inc.totalBytes) else null).joinToString(" · ").ifBlank { null })
        if (inc.needsAnswer) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UButton("Accept", { onAnswer(true) }, Modifier.weight(1f))
                UButton("Decline", { onAnswer(false) }, Modifier.weight(1f), variant = BtnVariant.Outline)
            }
        } else {
            Text("Receiving…", style = Type.small, color = t.mutedForeground)
            UProgress(progress)
        }
    }
}

// ------------------------------------------------------------------ Nearby

@Composable
private fun SectionHeader(title: String, trailing: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = Type.cardTitle, color = UI.t.foreground, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

@Composable
private fun NearbySection(s: UiState, a: HomeActions) {
    val t = UI.t
    val sending = s.send.phase == SendUi.Phase.SENDING || s.send.phase == SendUi.Phase.PREPARING
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader("Nearby") {
            if (s.modeOn) UButton(if (s.scanning) "Scanning…" else "Refresh", a.onRescan, variant = BtnVariant.Ghost, enabled = !s.scanning && !sending)
        }
        when {
            !s.polled -> repeat(2) { SkeletonRow() }
            !s.modeOn -> Muted("Turn AirDrop on to see devices nearby.")
            s.nearby.isEmpty() && (s.scanning || !s.scannedOnce) -> repeat(2) { SkeletonRow() }
            s.nearby.isEmpty() -> Muted(
                if (s.awdlPeerCount > 0) "Apple devices are in range, but none is accepting files. Open AirDrop on the device (Finder > AirDrop on a Mac, or the share sheet on an iPhone) and choose Everyone."
                else "No devices found. Open AirDrop on the other device and choose Everyone, then tap Refresh.",
            )
            else -> s.nearby.forEach { p -> DeviceRow(p, s.send, enabled = !sending || s.send.peerKey == p.key, onClick = { a.onPeer(p) }, onCancel = a.onCancelSend) }
        }
        if (s.modeOn && s.nearby.isNotEmpty()) Muted("Tap a device to choose files and send.")
    }
}

@Composable
private fun Muted(text: String) = Text(text, style = Type.small, color = UI.t.mutedForeground)

@Composable
private fun SkeletonRow() {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(10.dp)).border(1.dp, UI.t.border, RoundedCornerShape(10.dp)).padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(50)).background(UI.t.muted))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { Skeleton(width = 150.dp, height = 14.dp); Skeleton(width = 90.dp, height = 11.dp) }
    }
}

/** One nearby device. Shows the progress / result of a send inline while it is the target. */
@Composable
fun DeviceRow(p: Peer, send: SendUi, enabled: Boolean, onClick: () -> Unit, onCancel: () -> Unit) {
    val t = UI.t
    val mine = send.peerKey == p.key && send.phase != SendUi.Phase.IDLE
    val failed = mine && send.phase == SendUi.Phase.FAILED
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .border(1.dp, if (failed) t.destructive.copy(alpha = 0.6f) else t.border, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled && send.phase != SendUi.Phase.SENDING, onClick = onClick)
            .padding(12.dp).heightIn(min = 40.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NameAvatar(p.title)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(p.title, style = Type.bodyMedium, color = if (enabled) t.foreground else t.mutedForeground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DeviceGlyph(p.kind, t.mutedForeground, 14.dp)
                    Text(
                        when {
                            mine && send.phase == SendUi.Phase.SENDING -> "Sending ${send.fileLabel}"
                            mine && send.phase == SendUi.Phase.DONE -> send.message
                            else -> p.subtitle.ifBlank { "Tap to send files" }
                        },
                        style = Type.small, color = if (mine && send.phase == SendUi.Phase.DONE) t.success else t.mutedForeground, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (mine && send.phase == SendUi.Phase.SENDING) UButton("Cancel", onCancel, variant = BtnVariant.Ghost)
        }
        if (mine && send.phase == SendUi.Phase.SENDING) {
            UProgress(send.progress)
            Text("${send.message} · ${send.elapsedS}s", style = Type.small, color = t.mutedForeground)
        }
        if (failed) {
            Text(send.message, style = Type.small, color = t.destructive)
            Text("Tap to try again", style = Type.small, color = t.mutedForeground)
        }
    }
}

// ------------------------------------------------------------------ Received

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReceivedSection(s: UiState, a: HomeActions) {
    val t = UI.t
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader("Received") { if (s.received.isNotEmpty()) UButton("Open folder", a.onOpenFolder, variant = BtnVariant.Ghost) }
        if (!s.polled) { SkeletonRow() }
        else if (s.received.isEmpty()) Muted("Files you receive are saved in Download/AirDrop.")
        else {
            s.received.take(8).forEach { f ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(10.dp)).border(1.dp, t.border, RoundedCornerShape(10.dp))
                        .combinedClickable(onClick = { a.onOpen(f) }, onLongClick = { a.onShare(f) }).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(f.name, style = Type.bodyMedium, color = t.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${fmtSize(f.size)} · ${DateUtils.getRelativeTimeSpanString(f.timeMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)}", style = Type.small, color = t.mutedForeground)
                    }
                }
            }
            Muted("Tap to open · long-press to share")
        }
    }
}

// ------------------------------------------------------------------ Diagnostics

@Composable
private fun DiagnosticsSection(s: UiState, a: HomeActions) {
    val t = UI.t
    var open by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    UCard {
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
            Text("Diagnostics & settings", style = Type.cardTitle, color = t.foreground, modifier = Modifier.weight(1f))
            Text(if (open) "Hide" else "Show", style = Type.small, color = t.mutedForeground)
        }
        if (open) {
            USeparator()
            Text("Turn off when idle", style = Type.bodyMedium, color = t.foreground)
            val opts = listOf(1, 5, 10, 30, 0)
            Segmented(opts.map { if (it == 0) "Never" else "$it min" }, opts.indexOf(s.idleMin).coerceAtLeast(0), onSelect = { a.onIdle(opts[it]) })
            Muted(
                if (s.idleMin == 0) "AirDrop stays on until you turn it off."
                else "After ${s.idleMin} min without sending or receiving, AirDrop turns off and Wi-Fi comes back."
                    + if (s.modeOn && s.idleLeftS > 0) " (${s.idleLeftS / 60}:${"%02d".format(s.idleLeftS % 60)} left)" else "",
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Auto-accept from known devices", style = Type.bodyMedium, color = t.foreground)
                    Text("Devices you accepted before are accepted without asking.", style = Type.small, color = t.mutedForeground)
                }
                USwitch(s.autoTrust, a.onAutoTrust)
            }
            if (s.trusted.isNotEmpty()) UButton("Forget ${s.trusted.size} known device${if (s.trusted.size == 1) "" else "s"}", a.onForget, variant = BtnVariant.Outline)
            USeparator()
            Text("Status", style = Type.bodyMedium, color = t.foreground)
            if (!s.polled) { Skeleton(); Skeleton(); Skeleton() } else {
                StatusRow("Root", when (s.rootState) { true -> "Granted"; false -> "Denied"; null -> "Not checked" }, s.rootState)
                StatusRow("Driver", when (s.driver) { "awdl" -> "AWDL module"; "stock" -> "Original"; "none" -> "None"; else -> "Unknown" }, s.driver == "awdl")
                StatusRow("awdlmon0", s.mon, s.mon == "up")
                StatusRow("owly / awdl0", if (s.owly) "Running" else "Stopped", s.owly)
                StatusRow("Channel", if (s.modeOn && s.channelLabel.isNotBlank()) s.channelLabel else "–")
                StatusRow("AWDL peers", if (s.modeOn) s.awdlPeerCount.toString() else "–")
                StatusRow("Kernel", s.compat.kernel.ifBlank { "–" }, if (s.compat.checked) s.compat.ok else null)
                StatusRow("Compatibility gate", if (!s.compat.checked) "Not checked" else if (s.compat.ok) "Passed" else "Failed", if (s.compat.checked) s.compat.ok else null)
                if (s.bleStatus.isNotBlank()) StatusRow("Bluetooth beacon", s.bleStatus)
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable { showLog = !showLog }, verticalAlignment = Alignment.CenterVertically) {
                Text("Activity log", style = Type.bodyMedium, color = t.foreground, modifier = Modifier.weight(1f))
                Text(if (showLog) "Hide" else "Show", style = Type.small, color = t.mutedForeground)
            }
            if (showLog) {
                if (s.log.isEmpty()) Muted("Nothing yet.")
                else Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(t.muted).padding(8.dp)) {
                    s.log.takeLast(40).forEach { Text(it, style = Type.mono, color = t.mutedForeground) }
                }
            }
        }
    }
}
