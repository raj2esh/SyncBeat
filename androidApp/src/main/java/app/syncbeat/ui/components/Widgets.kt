package app.syncbeat.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.syncbeat.sync.SyncQuality
import app.syncbeat.ui.theme.SB

@Composable
fun GlassCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, padding: PaddingValues = PaddingValues(18.dp), content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(26.dp)
    val m = modifier.clip(shape).background(Brush.verticalGradient(listOf(Color(0x1FFFFFFF), Color(0x0DFFFFFF)))).border(BorderStroke(1.dp, SB.GlassStroke), shape).let { if (onClick != null) it.clickable(onClick = onClick) else it }
    Column(m.padding(padding), content = content)
}

@Composable
fun GradientButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true) {
    val shape = RoundedCornerShape(30.dp)
    Row(modifier.heightIn(min = 56.dp).shadow(if (enabled) 18.dp else 0.dp, shape, ambientColor = SB.Magenta, spotColor = SB.Magenta).clip(shape)
        .background(if (enabled) SB.BrandH else Brush.linearGradient(listOf(Color(0xFF4B4470), Color(0xFF4B4470)))).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        if (icon != null) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(10.dp)) }
        Text(text, color = Color.White, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
fun GhostButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    val shape = RoundedCornerShape(30.dp)
    Row(modifier.heightIn(min = 56.dp).clip(shape).background(Color(0x14FFFFFF)).border(1.dp, Color(0x40FFFFFF), shape).clickable(onClick = onClick).padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        if (icon != null) { Icon(icon, null, tint = SB.Ink, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(10.dp)) }
        Text(text, color = SB.Ink, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
fun Pill(text: String, color: Color, modifier: Modifier = Modifier, dot: Boolean = true) {
    Row(modifier.clip(RoundedCornerShape(99.dp)).background(color.copy(alpha = 0.14f)).border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(99.dp)).padding(horizontal = 11.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        if (dot) { Box(Modifier.size(7.dp).clip(CircleShape).background(color)); Spacer(Modifier.width(7.dp)) }
        Text(text, color = color, style = MaterialTheme.typography.labelMedium)
    }
}

fun qualityColor(q: SyncQuality?) = when (q) { SyncQuality.EXCELLENT -> SB.Good; SyncQuality.GOOD -> SB.Cyan; SyncQuality.RECOVERING -> SB.Warn; SyncQuality.UNSYNCED -> SB.Bad; null -> SB.Faint }
@Composable fun QualityPill(q: SyncQuality?, modifier: Modifier = Modifier) = Pill(q?.label ?: "Not measured", qualityColor(q), modifier)

@Composable
fun SectionHeader(title: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 26.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title.uppercase(), style = MaterialTheme.typography.labelSmall, color = SB.Muted, modifier = Modifier.weight(1f))
        if (action != null) Text(action, style = MaterialTheme.typography.labelMedium, color = SB.Cyan, modifier = Modifier.clickable { onAction?.invoke() })
    }
}

@Composable
fun IconBadge(icon: ImageVector, brush: Brush = SB.Brand, size: Int = 46) {
    Box(Modifier.size(size.dp).clip(RoundedCornerShape((size * 0.32).dp)).background(brush), contentAlignment = Alignment.Center) { Icon(icon, null, tint = Color.White, modifier = Modifier.size((size * 0.5).dp)) }
}

@Composable
fun Screen(title: String? = null, subtitle: String? = null, bottomPad: Int = 170, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        if (title != null) {
            Row(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.headlineMedium); if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = SB.Muted) }
                actions()
            }
        }
        content(); Spacer(Modifier.height(bottomPad.dp))
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(48.dp), tint = SB.Faint); Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleMedium); Spacer(Modifier.height(4.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = SB.Muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
fun MonoStat(label: String, value: String, modifier: Modifier = Modifier, color: Color = SB.Ink) {
    Column(modifier) { Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = SB.Faint); Text(value, fontFamily = SB.Mono, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = color) }
}
private val Int.sp get() = androidx.compose.ui.unit.TextUnit(this.toFloat(), androidx.compose.ui.unit.TextUnitType.Sp)
