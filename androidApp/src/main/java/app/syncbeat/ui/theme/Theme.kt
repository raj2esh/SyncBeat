package app.syncbeat.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object SB {
    val Midnight = Color(0xFF070512); val Navy = Color(0xFF0B1030); val Panel = Color(0xFF14102E)
    val Violet = Color(0xFF7C3AED); val Purple = Color(0xFFA855F7); val Magenta = Color(0xFFD946EF); val Pink = Color(0xFFF472B6); val Cyan = Color(0xFF22D3EE)
    val Ink = Color(0xFFF3F0FF); val Muted = Color(0xFFA79DCB); val Faint = Color(0xFF6F6796)
    val Good = Color(0xFF34D399); val Warn = Color(0xFFFBBF24); val Bad = Color(0xFFFB7185)
    val Glass = Color(0x14FFFFFF); val GlassStroke = Color(0x26FFFFFF)
    val Brand = Brush.linearGradient(listOf(Magenta, Violet))
    val BrandH = Brush.horizontalGradient(listOf(Magenta, Violet, Color(0xFF3B82F6)))
    val Scan = Brush.linearGradient(listOf(Color(0xFF3B82F6), Cyan))
    val Mono = FontFamily.Monospace
}

private val Scheme = darkColorScheme(
    primary = SB.Purple, onPrimary = Color.White, secondary = SB.Cyan, onSecondary = SB.Midnight, tertiary = SB.Pink,
    background = SB.Midnight, onBackground = SB.Ink, surface = SB.Panel, onSurface = SB.Ink, surfaceVariant = Color(0xFF1D1745), onSurfaceVariant = SB.Muted,
    error = SB.Bad, outline = Color(0xFF3B3366), primaryContainer = Color(0xFF3B1A78), onPrimaryContainer = Color(0xFFEBDDFF)
)
private val Type = Typography(
    displaySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black, fontSize = 44.sp, lineHeight = 44.sp, letterSpacing = (-1.5).sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-0.5).sp),
    headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 15.sp, letterSpacing = 0.3.sp),
    labelMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 12.sp, letterSpacing = 0.8.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 11.sp, letterSpacing = 1.2.sp)
)
val LocalReduceMotion = compositionLocalOf { false }

@Composable
fun SyncBeatTheme(reduceMotion: Boolean = false, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalReduceMotion provides reduceMotion) {
        MaterialTheme(colorScheme = Scheme, typography = Type, shapes = Shapes(small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(18.dp), large = RoundedCornerShape(28.dp)), content = content)
    }
}
