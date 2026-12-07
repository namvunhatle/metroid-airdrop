package com.namvunhatle.metroidairdrop.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.namvunhatle.metroidairdrop.CompatRules
import com.namvunhatle.metroidairdrop.OnboardingRules
import com.namvunhatle.metroidairdrop.UiState

/**
 * First-run checklist: root, Bluetooth/notifications, and the kernel/firmware compatibility gate.
 * Shown by MainActivity until the `onboarded` preference is set. Share sheet and QS tile never
 * show it: they are not first-run entry points.
 */
@Composable
fun OnboardingScreen(
    s: UiState,
    bluetoothGranted: Boolean,
    notificationsGranted: Boolean,
    onCheckAgain: () -> Unit,
    onRequestPermissions: () -> Unit,
    onContinue: () -> Unit,
) {
    val t = UI.t
    val ctx = LocalContext.current
    val supported = remember {
        runCatching { ctx.assets.open("supported.json").use { CompatRules.parseSupported(String(it.readBytes())) } }.getOrNull()
    }
    var permissionAsked by remember { mutableStateOf(false) }
    val gate = OnboardingRules.gate(s.rootState, s.compat.ok, bluetoothGranted, notificationsGranted)
    val permissionsOk = bluetoothGranted && notificationsGranted

    fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(intent) }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 20.dp, 16.dp, 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Set up AirDrop", style = Type.title, color = t.foreground)
            Text("Three checks before the first transfer. It takes about a minute.", style = Type.body, color = t.mutedForeground)
        }

        // ---------------------------------------------------------------- 1. root
        Step(1, "Root access") {
            StatusRow(
                "Root",
                when (s.rootState) {
                    true -> "Granted"
                    false -> "Denied"
                    null -> if (s.compat.checked) "Denied" else "Checking…"
                },
                s.rootState,
            )
            Text(
                "AirDrop mode loads a kernel module, so Metroid AirDrop needs root. In KernelSU, KernelSU Next, " +
                    "SukiSU or Magisk, open Superuser and allow Metroid AirDrop.",
                style = Type.small, color = t.mutedForeground,
            )
            Text(
                "If the root came from a temporary method without a manager app, add this app to the KernelSU " +
                    "allowlist (`ksud`) instead, then check again.",
                style = Type.small, color = t.mutedForeground,
            )
            if (s.rootState == false && s.compat.message.isNotBlank()) UAlert("Root was denied", s.compat.message, destructive = true)
            UButton("Check again", onCheckAgain, variant = BtnVariant.Outline)
        }

        // ---------------------------------------------------------------- 2. permissions
        Step(2, "Bluetooth and notifications") {
            StatusRow("Bluetooth", if (bluetoothGranted) "Granted" else "Not granted", bluetoothGranted)
            StatusRow("Notifications", if (notificationsGranted) "Granted" else "Not granted", notificationsGranted)
            Text(
                "Bluetooth lets nearby iPhones and Macs find this phone and is a fallback while receiving. " +
                    "Notifications show incoming files and the AirDrop status.",
                style = Type.small, color = t.mutedForeground,
            )
            if (gate.bluetoothMissing) {
                UAlert(
                    "Bluetooth is not granted",
                    "Sending to an iPhone or Mac needs Bluetooth. You can continue without it, but Apple devices may not find this phone.",
                )
            }
            if (!permissionsOk) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!permissionAsked) {
                        UButton("Grant", {
                            permissionAsked = true
                            onRequestPermissions()
                        })
                    } else {
                        UButton("Open app settings", ::openAppSettings, variant = BtnVariant.Outline)
                    }
                }
            }
        }

        // ---------------------------------------------------------------- 3. compatibility
        Step(3, "Compatibility") {
            when {
                !s.compat.checked -> {
                    Skeleton(width = 180.dp, height = 14.dp)
                    Text("Checking the kernel and firmware…", style = Type.small, color = t.mutedForeground)
                }
                s.compat.ok -> UBadge("Supported", "default")
                else -> UAlert(
                    "Not supported",
                    s.compat.message.ifBlank { "This build was not verified for this phone." },
                    destructive = true,
                )
            }
            if (s.compat.kernel.isNotBlank()) StatusRow("Phone kernel", s.compat.kernel, if (s.compat.checked) s.compat.ok else null)
            if (supported != null) {
                USeparator()
                Text("This build was verified against", style = Type.bodyMedium, color = t.foreground)
                StatusRow("Kernel", supported.kernels.joinToString(", "))
                supported.fingerprints.firstOrNull()?.let { Text(it, style = Type.mono, color = t.mutedForeground) }
                supported.stockModules.forEach { (name, hash) -> StatusRow(name, hash.take(12) + "…") }
            }
            UButton("Check again", onCheckAgain, variant = BtnVariant.Outline)
        }

        USeparator()
        UButton("Continue", onContinue, Modifier.fillMaxWidth(), enabled = gate.canContinue)
        val hint = when (gate.blockedBy) {
            "root" -> "Root access is required. Grant it, then tap Check again."
            "compat" -> "This phone's kernel or firmware is not supported by this build, so AirDrop cannot start."
            else -> "You can change permissions later in Android settings."
        }
        Text(hint, style = Type.small, color = t.mutedForeground)
    }
}

@Composable
private fun Step(number: Int, title: String, content: @Composable ColumnScope.() -> Unit) {
    val t = UI.t
    UCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.size(22.dp).clip(CircleShape).background(t.muted),
                contentAlignment = Alignment.Center,
            ) { Text("$number", style = Type.smallMedium, color = t.foreground) }
            Text(title, style = Type.cardTitle, color = t.foreground)
        }
        content()
    }
}
