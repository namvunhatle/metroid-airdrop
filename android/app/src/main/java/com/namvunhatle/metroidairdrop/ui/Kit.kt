package com.namvunhatle.metroidairdrop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.namvunhatle.metroidairdrop.DeviceKind

/** Tiny line glyphs for the device kinds (no icon font: material-icons-core has no laptop/tablet). */
@Composable
fun DeviceGlyph(kind: DeviceKind, tint: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height; val sw = 1.5.dp.toPx(); val r = CornerRadius(2.dp.toPx())
        val st = Stroke(sw, cap = StrokeCap.Round)
        when (kind) {
            DeviceKind.MAC -> {
                drawRoundRect(tint, Offset(w * .14f, h * .2f), Size(w * .72f, h * .46f), r, st)
                drawLine(tint, Offset(w * .04f, h * .82f), Offset(w * .96f, h * .82f), sw, StrokeCap.Round)
            }
            DeviceKind.IPHONE -> drawRoundRect(tint, Offset(w * .3f, h * .06f), Size(w * .4f, h * .88f), r, st)
            DeviceKind.IPAD -> drawRoundRect(tint, Offset(w * .16f, h * .1f), Size(w * .68f, h * .8f), r, st)
            DeviceKind.OTHER -> drawCircle(tint, w * .32f, style = st)
        }
    }
}

@Composable
fun Skeleton(width: Dp? = null, height: Dp = 14.dp, modifier: Modifier = Modifier) {
    Box(
        (if (width != null) modifier.width(width) else modifier.fillMaxWidth()).height(height)
            .clip(RoundedCornerShape(6.dp)).background(UI.t.muted),
    )
}

@Composable
fun NameAvatar(name: String, size: Dp = 40.dp) {
    val t = UI.t
    Box(Modifier.size(size).clip(CircleShape).background(t.muted), contentAlignment = Alignment.Center) {
        Text(name.trim().firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?", style = Type.bodyMedium, color = t.foreground)
    }
}

fun fmtSize(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> "${"%.0f".format(b / 1024.0)} KB"
    b < 1024L * 1024 * 1024 -> "${"%.1f".format(b / 1048576.0)} MB"
    else -> "${"%.2f".format(b / 1073741824.0)} GB"
}
