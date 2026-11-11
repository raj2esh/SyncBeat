package app.syncbeat.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.syncbeat.ui.theme.LocalReduceMotion
import app.syncbeat.ui.theme.SB
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun AuroraBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val reduce = LocalReduceMotion.current
    val t = rememberInfiniteTransition(label = "aurora")
    val p by t.animateFloat(0f, 1f, infiniteRepeatable(tween(16000, easing = LinearEasing), RepeatMode.Reverse), label = "p")
    val k = if (reduce) 0.5f else p
    Box(modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(SB.Midnight)
            drawRect(Brush.radialGradient(listOf(Color(0xCC4C1D95), Color.Transparent), Offset(size.width * (0.2f + 0.25f * k), size.height * 0.08f), size.width * 0.95f))
            drawRect(Brush.radialGradient(listOf(Color(0x990E7490), Color.Transparent), Offset(size.width * (1.0f - 0.2f * k), size.height * 0.42f), size.width * 0.75f))
            drawRect(Brush.radialGradient(listOf(Color(0x80A21CAF), Color.Transparent), Offset(size.width * (0.1f + 0.2f * k), size.height * 0.98f), size.width * 0.85f))
        }
        content()
    }
}

/** Concentric pulse rings around a glowing core. [level] is the real measured output level (0..1) so the rings react to the actual audio. */
@Composable
fun PulseRings(level: Float, active: Boolean, size: Dp, modifier: Modifier = Modifier) {
    val reduce = LocalReduceMotion.current
    val t = rememberInfiniteTransition(label = "rings")
    val speedMs = if (active) 3200 else 6500
    val ph by t.animateFloat(0f, 1f, infiniteRepeatable(tween(speedMs, easing = LinearEasing)), label = "ph")
    val lvl by animateFloatAsState(level.coerceIn(0f, 1f), tween(90), label = "lvl")
    Canvas(modifier.size(size)) {
        val c = center; val r = this.size.minDimension / 2
        val rings = 4
        for (i in 0 until rings) {
            val f = ((if (reduce) 0.5f else ph) + i.toFloat() / rings) % 1f
            val rad = r * (0.34f + 0.66f * f)
            val a = (1f - f) * (if (active) 0.75f else 0.35f)
            drawCircle(Brush.sweepGradient(listOf(SB.Magenta.copy(alpha = a), SB.Cyan.copy(alpha = a * 0.8f), SB.Purple.copy(alpha = a), SB.Magenta.copy(alpha = a)), c), rad, c, style = Stroke(width = 2.2f + 3f * (1 - f)))
        }
        val core = r * (0.30f + 0.06f * lvl)
        drawCircle(Brush.radialGradient(listOf(Color(0x66D946EF), Color.Transparent), c, core * 3.0f), core * 3.0f, c)
        drawCircle(Brush.radialGradient(listOf(Color(0xFFF5D0FE), Color(0xFFC026D3), Color(0xFF5B21B6)), Offset(c.x - core * 0.3f, c.y - core * 0.4f), core * 1.5f), core, c)
    }
}

/** Real spectrum (FFT of the PCM being played). */
@Composable
fun SpectrumBars(bands: FloatArray, modifier: Modifier = Modifier, mirrored: Boolean = true) {
    Canvas(modifier) {
        val n = bands.size; if (n == 0) return@Canvas
        val gap = 4f; val w = (size.width - gap * (n - 1)) / n; val mid = size.height / 2
        for (i in 0 until n) {
            val h = (bands[i].coerceIn(0f, 1f) * size.height * (if (mirrored) 0.5f else 1f)).coerceAtLeast(3f)
            val x = i * (w + gap)
            val br = Brush.verticalGradient(listOf(SB.Cyan, SB.Purple, SB.Magenta), if (mirrored) mid - h else size.height - h, if (mirrored) mid + h else size.height)
            if (mirrored) drawRoundRect(br, Offset(x, mid - h), Size(w, h * 2), CornerRadius(w / 2)) else drawRoundRect(br, Offset(x, size.height - h), Size(w, h), CornerRadius(w / 2))
        }
    }
}

/** Idle wave used only when nothing is playing (clearly decorative; it is not tied to audio). */
@Composable
fun IdleWave(modifier: Modifier = Modifier) {
    val reduce = LocalReduceMotion.current
    val t = rememberInfiniteTransition(label = "wave"); val ph by t.animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(4000, easing = LinearEasing)), label = "ph")
    Canvas(modifier) {
        val mid = size.height / 2; val path = androidx.compose.ui.graphics.Path()
        for (x in 0..size.width.toInt() step 6) { val y = mid + sin(x / 38f + (if (reduce) 0f else ph)) * mid * 0.35f; if (x == 0) path.moveTo(0f, y) else path.lineTo(x.toFloat(), y) }
        drawPath(path, SB.BrandH, style = Stroke(3f, cap = StrokeCap.Round), alpha = 0.55f)
    }
}

/**
 * Scannable room QR: pure black modules on white, pixel-aligned, with the full 4-module quiet zone the QR spec requires. The
 * rounded frame is drawn OUTSIDE the quiet zone (an earlier version used a 1-module margin clipped by rounded corners and was hard to scan).
 */
@Composable
fun QrImage(text: String, size: Dp, modifier: Modifier = Modifier) {
    val matrix = remember(text) { QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.ERROR_CORRECTION to com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.M)) }
    Canvas(modifier.size(size)) {
        drawRect(Color.White)
        val n = matrix.width; val quiet = 4
        val cell = kotlin.math.floor(this.size.width / (n + 2 * quiet)).coerceAtLeast(1f)     // whole pixels: crisp edges
        val ox = (this.size.width - cell * n) / 2f; val oy = (this.size.height - cell * n) / 2f
        for (y in 0 until n) for (x in 0 until n) if (matrix.get(x, y)) drawRect(Color.Black, Offset(ox + x * cell, oy + y * cell), Size(cell, cell))
    }
}
