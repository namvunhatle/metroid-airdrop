package com.namvunhatle.metroidairdrop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun UCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(UI.t.card)
            .border(1.dp, UI.t.border, RoundedCornerShape(10.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content,
    )
}

@Composable fun CardTitle(title: String, desc: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = Type.cardTitle, color = UI.t.foreground)
        if (desc != null) Text(desc, style = Type.small, color = UI.t.mutedForeground)
    }
}

enum class BtnVariant { Default, Outline, Ghost, Destructive }

@Composable
fun UButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, variant: BtnVariant = BtnVariant.Default, enabled: Boolean = true) {
    val t = UI.t
    val (bg, fg, stroke) = when (variant) {
        BtnVariant.Default -> Triple(t.primary, t.primaryForeground, null)
        BtnVariant.Destructive -> Triple(t.destructive, Color.White, null)
        BtnVariant.Outline -> Triple(t.background, t.foreground, t.border)
        BtnVariant.Ghost -> Triple(Color.Transparent, t.foreground, null)
    }
    val alpha = if (enabled) 1f else 0.5f
    Box(
        modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(6.dp)).background(bg.copy(alpha = bg.alpha * alpha))
            .then(if (stroke != null) Modifier.border(1.dp, stroke, RoundedCornerShape(6.dp)) else Modifier)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = Type.bodyMedium, color = fg.copy(alpha = alpha)) }
}

@Composable
fun UBadge(text: String, kind: String = "secondary") {
    val t = UI.t
    val (bg, fg, stroke) = when (kind) {
        "default" -> Triple(t.primary, t.primaryForeground, null)
        "destructive" -> Triple(t.destructive, Color.White, null)
        "outline" -> Triple(Color.Transparent, t.foreground, t.border)
        else -> Triple(t.muted, t.foreground, null)
    }
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(bg)
            .then(if (stroke != null) Modifier.border(1.dp, stroke, RoundedCornerShape(50)) else Modifier)
            .padding(horizontal = 10.dp, vertical = 2.dp),
    ) { Text(text, style = Type.smallMedium, color = fg, maxLines = 1) }
}

@Composable
fun USwitch(checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    val t = UI.t
    Switch(
        checked = checked, onCheckedChange = onChange, enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = t.primaryForeground, checkedTrackColor = t.primary, checkedBorderColor = t.primary,
            uncheckedThumbColor = t.background, uncheckedTrackColor = t.border, uncheckedBorderColor = t.border,
        ),
    )
}

@Composable
fun UAlert(title: String, text: String, destructive: Boolean = false) {
    val t = UI.t
    val c = if (destructive) t.destructive else t.foreground
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).border(1.dp, if (destructive) t.destructive.copy(alpha = 0.5f) else t.border, RoundedCornerShape(8.dp)).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.padding(top = 2.dp).size(16.dp).clip(CircleShape).border(1.5.dp, c, CircleShape), contentAlignment = Alignment.Center) {
            Text("!", style = Type.small, color = c)
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Type.bodyMedium, color = c)
            Text(text, style = Type.small, color = if (destructive) t.destructive.copy(alpha = 0.9f) else t.mutedForeground)
        }
    }
}

@Composable
fun UProgress(value: Float?, modifier: Modifier = Modifier) {
    val t = UI.t
    Box(modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)).background(t.muted)) {
        if (value != null) Box(Modifier.fillMaxHeight().fillMaxWidth(value.coerceIn(0f, 1f)).background(t.primary))
        else androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxSize(), color = t.primary, trackColor = t.muted)
    }
}

@Composable
fun USeparator() { Box(Modifier.fillMaxWidth().height(1.dp).background(UI.t.border)) }

@Composable
fun UInput(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val t = UI.t
    BasicTextField(
        value = value, onValueChange = onChange, enabled = enabled, singleLine = true,
        textStyle = Type.body.copy(color = t.foreground), cursorBrush = SolidColor(t.foreground),
        modifier = modifier.fillMaxWidth().heightIn(min = 40.dp).clip(RoundedCornerShape(6.dp)).border(1.dp, t.border, RoundedCornerShape(6.dp)),
        decorationBox = { inner -> Box(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), contentAlignment = Alignment.CenterStart) { inner() } },
    )
}

/** shadcn ToggleGroup / Tabs-style segmented control. */
@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val t = UI.t
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(t.muted).padding(3.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        options.forEachIndexed { i, o ->
            val on = i == selected
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(6.dp)).background(if (on) t.background else Color.Transparent)
                    .then(if (on) Modifier.border(1.dp, t.border, RoundedCornerShape(6.dp)) else Modifier)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onSelect(i) }.padding(vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) { Text(o, style = Type.bodyMedium, color = if (on) t.foreground else t.mutedForeground, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
fun StatusRow(label: String, value: String, ok: Boolean? = null) {
    val t = UI.t
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = Type.body, color = t.mutedForeground, modifier = Modifier.weight(1f))
        if (ok != null) Box(Modifier.padding(end = 8.dp).size(7.dp).clip(CircleShape).background(if (ok) t.success else t.mutedForeground.copy(alpha = 0.5f)))
        Text(value, style = Type.bodyMedium, color = t.foreground)
    }
}

@Composable
fun Avatar(label: String) {
    val t = UI.t
    Box(Modifier.size(36.dp).clip(CircleShape).background(t.muted), contentAlignment = Alignment.Center) {
        Text(label.firstOrNull()?.uppercase() ?: "?", style = Type.bodyMedium, color = t.foreground)
    }
}

