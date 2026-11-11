@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.syncbeat.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.syncbeat.BuildConfig
import app.syncbeat.ui.*
import app.syncbeat.ui.components.*
import app.syncbeat.ui.theme.SB

@Composable
fun ProfileScreen(setReduce: (Boolean) -> Unit) {
    val sm = LocalSession.current
    var name by remember { mutableStateOf(sm.prefs.deviceName) }; var reduce by remember { mutableStateOf(sm.prefs.reduceMotion) }; var guestCtl by remember { mutableStateOf(sm.prefs.guestsMayControl) }
    var cleared by remember { mutableStateOf(false) }
    Screen("Profile", "This device") {
        GlassCard(Modifier.fillMaxWidth().padding(top = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { PulseRings(0f, false, 64.dp); Spacer(Modifier.width(14.dp)); Column { Text(name, style = MaterialTheme.typography.titleLarge); Text("Device ID ${sm.prefs.deviceId.take(8)}", style = MaterialTheme.typography.bodySmall, color = SB.Muted, fontFamily = SB.Mono) } }
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(name, { name = it.take(32) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Device name shown to others") }, shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { sm.prefs.deviceName = name }), keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done))
            TextButton({ sm.prefs.deviceName = name }) { Text("Save name") }
        }
        SectionHeader("Preferences")
        GlassCard(Modifier.fillMaxWidth()) {
            SwitchRow("Reduce motion", "Calmer background and rings", reduce) { reduce = it; setReduce(it) }
            SwitchRow("Guests can control playback", "Default for rooms you host", guestCtl) { guestCtl = it; sm.prefs.guestsMayControl = it }
        }
        SectionHeader("Privacy")
        GlassCard(Modifier.fillMaxWidth()) {
            Text("• No account, no analytics, no ads, no cloud.\n• Your music stays on this phone. Only people in your room receive tracks, over an encrypted, authenticated local connection, and only while the room is open.\n• Received tracks are cached temporarily and deleted when you leave.\n• Rooms are protected by a random code; without it a device cannot join or read anything.\n• Only your device name and a random device ID are shared with the room.", style = MaterialTheme.typography.bodyMedium, color = SB.Muted)
            TextButton({ sm.prefs.clearRecents(); cleared = true }) { Text(if (cleared) "Session history cleared" else "Clear session history") }
        }
        SectionHeader("Good to know")
        GlassCard(Modifier.fillMaxWidth()) { Text("• Phones need to reach each other on one network (same Wi-Fi or a hotspot).\n• Software sync is measured and shown honestly, but speaker delay differs between phones. Calibrate in Devices.\n• Android may pause apps in the background; keep SyncBeat open or leave its notification on.\n• Online streaming services are not integrated; see docs/MUSIC_SOURCE_POLICY.md.", style = MaterialTheme.typography.bodyMedium, color = SB.Muted) }
        SectionHeader("About")
        Text("SyncBeat ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium, color = SB.Muted)
    }
}

@Composable
private fun SwitchRow(title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.titleMedium); Text(body, style = MaterialTheme.typography.bodySmall, color = SB.Muted) }; Switch(checked, onChange) }
}
