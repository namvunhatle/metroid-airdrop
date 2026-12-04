package com.namvunhatle.metroidairdrop.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** shadcn/ui "zinc" tokens. */
data class Tokens(
    val background: Color, val foreground: Color,
    val card: Color, val muted: Color, val mutedForeground: Color,
    val border: Color, val primary: Color, val primaryForeground: Color,
    val destructive: Color, val success: Color, val ring: Color,
)

val LightTokens = Tokens(
    background = Color(0xFFFFFFFF), foreground = Color(0xFF09090B),
    card = Color(0xFFFFFFFF), muted = Color(0xFFF4F4F5), mutedForeground = Color(0xFF71717A),
    border = Color(0xFFE4E4E7), primary = Color(0xFF18181B), primaryForeground = Color(0xFFFAFAFA),
    destructive = Color(0xFFDC2626), success = Color(0xFF16A34A), ring = Color(0xFFA1A1AA),
)
val DarkTokens = Tokens(
    background = Color(0xFF09090B), foreground = Color(0xFFFAFAFA),
    card = Color(0xFF09090B), muted = Color(0xFF27272A), mutedForeground = Color(0xFFA1A1AA),
    border = Color(0xFF27272A), primary = Color(0xFFFAFAFA), primaryForeground = Color(0xFF18181B),
    destructive = Color(0xFFEF4444), success = Color(0xFF22C55E), ring = Color(0xFFD4D4D8),
)

val LocalTokens = staticCompositionLocalOf { LightTokens }
object UI { val t: Tokens @Composable get() = LocalTokens.current }

private val Sans = FontFamily.SansSerif
object Type {
    val title = TextStyle(fontFamily = Sans, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.4).sp)
    val cardTitle = TextStyle(fontFamily = Sans, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.1).sp)
    val body = TextStyle(fontFamily = Sans, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal)
    val bodyMedium = body.copy(fontWeight = FontWeight.Medium)
    val small = TextStyle(fontFamily = Sans, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal)
    val smallMedium = small.copy(fontWeight = FontWeight.Medium)
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp)
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val t = if (isSystemInDarkTheme()) DarkTokens else LightTokens
    val scheme = if (isSystemInDarkTheme()) darkColorScheme(
        primary = t.primary, onPrimary = t.primaryForeground, background = t.background, onBackground = t.foreground,
        surface = t.card, onSurface = t.foreground, error = t.destructive, outline = t.border,
    ) else lightColorScheme(
        primary = t.primary, onPrimary = t.primaryForeground, background = t.background, onBackground = t.foreground,
        surface = t.card, onSurface = t.foreground, error = t.destructive, outline = t.border,
    )
    CompositionLocalProvider(LocalTokens provides t) {
        MaterialTheme(colorScheme = scheme, shapes = Shapes(small = RoundedCornerShape(6.dp), medium = RoundedCornerShape(8.dp), large = RoundedCornerShape(12.dp)), typography = Typography(), content = content)
    }
}
