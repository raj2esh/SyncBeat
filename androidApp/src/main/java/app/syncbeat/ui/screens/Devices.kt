@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.syncbeat.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.syncbeat.session.DeviceUi
import app.syncbeat.session.Role
import app.syncbeat.ui.*
import app.syncbeat.ui.components.*
import app.syncbeat.ui.theme.SB
import kotlinx.coroutines.launch

@Composable
fun DevicesScreen() {
    val sm = LocalSession.current; val scope = rememberCoroutineScope()
    val role by sm.role.collectAsState(); val devices by sm.devices.collectAsState(); val diag by sm.diag.collectAsState(); val quality by sm.quality.collectAsState(); val net by sm.net.collectAsState(); val nearby by sm.nearby.collectAsState()
    var calib by remember { mutableFloatStateOf(sm.latency.calibrationUs() / 1000f) }
    Screen("Devices", "Live synchronisation and diagnostics") {
        SectionHeader("This phone")
        GlassCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) { Text(if (role == Role.NONE) "No active room" else if (role == Role.HOST) "Reference clock (host)" else "Clock sync to host", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f)); if (role != Role.NONE) QualityPill(quality) }
            if (role == Role.NONE) Text("Join or create a room to see live measurements. Nothing on this screen is simulated.", style = MaterialTheme.typography.bodyMedium, color = SB.Muted, modifier = Modifier.padding(top = 6.dp))
            else if (role == Role.HOST) Text("Other phones measure their clock against this one. Per-device numbers appear below as each guest reports them.", style = MaterialTheme.typography.bodyMedium, color = SB.Muted, modifier = Modifier.padding(top = 6.dp))
            else diag?.let { d ->
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth()) { MonoStat("Clock offset", fmtSigned(d.offsetUs), Modifier.weight(1f)); MonoStat("Uncertainty", "±" + fmtUs(d.uncertaintyUs), Modifier.weight(1f)) }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth()) { MonoStat("Clock drift", d.driftPpm?.let { "%+.1f ppm".format(it) } ?: "—", Modifier.weight(1f)); MonoStat("Round trip", fmtUs(d.rttUs), Modifier.weight(1f)) }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth()) { MonoStat("Playback error", fmtSigned(d.errorUs), Modifier.weight(1f)); MonoStat("Speed", "%.3f×".format(d.rate), Modifier.weight(1f)) }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth()) { MonoStat("Samples used", d.samples.toString(), Modifier.weight(1f)); MonoStat("Reconnects", d.reconnects.toString(), Modifier.weight(1f)) }
                Spacer(Modifier.height(10.dp)); Text("Software view: it cannot see speaker-path delay. Use latency calibration below for that.", style = MaterialTheme.typography.bodySmall, color = SB.Faint)
            }
        }
        if (role != Role.NONE) {
            SectionHeader("Connected devices · ${devices.size}")
            devices.forEach { d -> DeviceCard(d, canManage = role == Role.HOST && !d.isHost && !d.isSelf, onKick = { scope.launch { sm.kick(d.id) } }, onVolume = { v, m -> scope.launch { sm.setGuestVolume(d.id, v, m) } }, onLatency = { ms -> scope.launch { sm.setGuestLatency(d.id, ms) } }); Spacer(Modifier.height(10.dp)) }
        }
        SectionHeader("Latency calibration")
        GlassCard(Modifier.fillMaxWidth()) {
            Text("Different phones have different speaker delays. If this phone sounds late next to another, move it earlier.", style = MaterialTheme.typography.bodyMedium, color = SB.Muted)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Offset", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f)); Text("%+.0f ms".format(calib), fontFamily = SB.Mono, fontWeight = FontWeight.Bold, color = SB.Cyan) }
            Slider(calib, { calib = Math.round(it).toFloat() }, valueRange = -200f..200f, onValueChangeFinished = { sm.setOwnLatency(calib.toInt()) }, colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = SB.Cyan))
            Text("Positive = this phone is audible later than reported, so playback starts earlier. Measured by recording both phones with a microphone (see docs/LATENCY_CALIBRATION.md). Fixed start lead: ${sm.latency.startLeadUs() / 1000} ms.", style = MaterialTheme.typography.bodySmall, color = SB.Faint)
            TextButton({ calib = 0f; sm.setOwnLatency(0) }) { Text("Reset to 0") }
        }
        SectionHeader("Connection")
        GlassCard(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth()) { MonoStat("Network", net.label, Modifier.weight(1f)); MonoStat("Address", net.ip ?: "—", Modifier.weight(1f)) }
            Spacer(Modifier.height(10.dp)); Row(Modifier.fillMaxWidth()) { MonoStat("Transport", "TCP + AEAD", Modifier.weight(1f)); MonoStat("Rooms seen", nearby.size.toString(), Modifier.weight(1f)) }
            Spacer(Modifier.height(10.dp)); Text("Wi-Fi Direct and Bluetooth-assisted setup are not implemented in this version; use the same Wi-Fi or a phone hotspot.", style = MaterialTheme.typography.bodySmall, color = SB.Faint)
        }
    }
}

@Composable
fun DeviceCard(d: DeviceUi, canManage: Boolean, onKick: () -> Unit, onVolume: (Float, Boolean) -> Unit, onLatency: (Int) -> Unit = {}) {
    var vol by remember { mutableFloatStateOf(1f) }; var muted by remember { mutableStateOf(false) }
    var cal by remember(d.id) { mutableIntStateOf(d.calibrationMs ?: 0) }
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(platformIcon(d.platform), if (d.isHost) SB.Brand else SB.Scan, 46); Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) { Text(d.name + if (d.isSelf) "  (you)" else "", style = MaterialTheme.typography.titleMedium, maxLines = 1); Text("${if (d.isHost) "Host" else platformLabel(d.platform)} · ${d.connection.uppercase()}", style = MaterialTheme.typography.bodySmall, color = SB.Muted) }
            if (!d.isHost) QualityPill(d.quality)
        }
        if (!d.isHost) {
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth()) { MonoStat("State", d.state, Modifier.weight(1f)); MonoStat("Error", fmtSigned(d.driftUs), Modifier.weight(1f)); MonoStat("Buffer", d.bufferMs?.let { "${it} ms" } ?: "—", Modifier.weight(1f)) }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth()) { MonoStat("Clock ±", fmtUs(d.clockUncertaintyUs), Modifier.weight(1f)); MonoStat("Drift", d.clockDriftPpm?.let { "%+.0f ppm".format(it) } ?: "—", Modifier.weight(1f)); MonoStat("Speed", d.rate?.let { "%.3f×".format(it) } ?: "—", Modifier.weight(1f)) }
        }
        if (canManage) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ muted = !muted; onVolume(vol, muted) }) { Icon(if (muted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp, if (muted) "Unmute" else "Mute", tint = if (muted) SB.Bad else SB.Ink) }
                Slider(vol, { vol = it }, Modifier.weight(1f), onValueChangeFinished = { onVolume(vol, muted) }, colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = SB.Purple))
                IconButton(onKick) { Icon(Icons.Filled.PersonRemove, "Remove from room", tint = SB.Bad) }
            }
            // Live fine-tune: listen, then nudge this phone's sound earlier (+) or later (-) until it lines up. Applied immediately.
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("SOUND DELAY", style = MaterialTheme.typography.labelSmall, color = SB.Faint); Text("%+d ms".format(cal), fontFamily = SB.Mono, fontWeight = FontWeight.Bold, color = SB.Cyan) }
                for (step in listOf(-10, -1, 1, 10)) {
                    OutlinedButton({ cal = (cal + step).coerceIn(-300, 300); onLatency(cal) }, Modifier.padding(start = 6.dp), contentPadding = PaddingValues(horizontal = 10.dp)) { Text(if (step > 0) "+$step" else "$step", fontFamily = SB.Mono) }
                }
            }
            Text("Sounds late next to the host? Press + to start this phone earlier. Early? Press −.", style = MaterialTheme.typography.bodySmall, color = SB.Faint)
        }
    }
}
private val Color = androidx.compose.ui.graphics.Color
