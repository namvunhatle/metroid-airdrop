package com.namvunhatle.metroidairdrop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.namvunhatle.metroidairdrop.*

data class ShareActions(
    val onConfirmWifi: () -> Unit,
    val onPeer: (Peer) -> Unit,
    val onCancelSend: () -> Unit,
    val onRescan: () -> Unit,
    val onClose: () -> Unit,
    val onTurnOffAndClose: () -> Unit,
)

/** The translucent bottom sheet shown by the share target: scrim + sheet at the bottom. */
@Composable
fun ShareSheet(s: UiState, fileNames: List<String>?, totalBytes: Long, needsWifiConfirm: Boolean, a: ShareActions) {
    val t = UI.t
    val sending = s.send.phase == SendUi.Phase.SENDING
    val done = s.send.phase == SendUi.Phase.DONE
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)).clickable(enabled = !sending) { a.onClose() }) {
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = 640.dp)
                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).background(t.background)
                .clickable(enabled = false) {}.navigationBarsPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).size(36.dp, 4.dp).clip(RoundedCornerShape(50)).background(t.border))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Send with AirDrop", style = Type.title, color = t.foreground)
                Text(
                    when {
                        fileNames == null -> "Preparing files…"
                        fileNames.isEmpty() -> "Nothing to send."
                        fileNames.size == 1 -> "${fileNames[0]} · ${fmtSize(totalBytes)}"
                        else -> "${fileNames.size} files · ${fmtSize(totalBytes)}"
                    },
                    style = Type.body, color = t.mutedForeground, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    needsWifiConfirm -> {
                        UAlert("Wi-Fi will be turned off", "This phone's Wi-Fi chip can't do AirDrop and Wi-Fi at once. AirDrop is switched on now and Wi-Fi comes back when it is switched off.")
                        UButton("Turn on AirDrop", a.onConfirmWifi, Modifier.fillMaxWidth())
                    }
                    s.error != null -> UAlert("AirDrop can't start", s.error, destructive = true)
                    s.busy != null || (!s.modeOn && s.polled) -> {
                        Text(s.busy ?: "Turning on AirDrop…", style = Type.bodyMedium, color = t.foreground)
                        UProgress(null)
                        Text("Wi-Fi is switched off while AirDrop is on.", style = Type.small, color = t.mutedForeground)
                    }
                    !s.polled -> repeat(2) { Skeleton(height = 64.dp) }
                    else -> {
                        if (s.nearby.isEmpty() && (s.scanning || !s.scannedOnce)) {
                            Text("Looking for devices…", style = Type.small, color = t.mutedForeground)
                            repeat(2) { Skeleton(height = 64.dp) }
                        } else if (s.nearby.isEmpty()) {
                            Text("No devices found. Open AirDrop on the other device and choose Everyone.", style = Type.small, color = t.mutedForeground)
                        } else {
                            s.nearby.forEach { p ->
                                DeviceRow(p, s.send, enabled = fileNames?.isNotEmpty() == true && (!sending || s.send.peerKey == p.key), onClick = { a.onPeer(p) }, onCancel = a.onCancelSend)
                            }
                        }
                    }
                }
            }
            if (s.modeOn && !needsWifiConfirm) {
                if (done && s.startedByShare) {
                    USeparator()
                    Text("Turn AirDrop off and restore Wi-Fi?", style = Type.bodyMedium, color = t.foreground)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        UButton("Turn off", a.onTurnOffAndClose, Modifier.weight(1f))
                        UButton("Keep on", a.onClose, Modifier.weight(1f), variant = BtnVariant.Outline)
                    }
                } else if (!sending) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        UButton(if (s.scanning) "Scanning…" else "Refresh", a.onRescan, Modifier.weight(1f), variant = BtnVariant.Outline, enabled = !s.scanning)
                        UButton(if (done) "Done" else "Close", a.onClose, Modifier.weight(1f), variant = if (done) BtnVariant.Default else BtnVariant.Ghost)
                    }
                }
            } else if (!sending && !needsWifiConfirm) {
                UButton("Close", a.onClose, Modifier.fillMaxWidth(), variant = BtnVariant.Ghost)
            }
        }
    }
}
