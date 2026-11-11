@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.syncbeat.ui.screens

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.syncbeat.net.RoomAdvert
import app.syncbeat.security.JoinInfo
import app.syncbeat.session.Role
import app.syncbeat.sync.SyncQuality
import app.syncbeat.ui.*
import app.syncbeat.ui.components.*
import app.syncbeat.ui.theme.SB
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(onCreate: () -> Unit, onJoin: () -> Unit, onJoinNearby: () -> Unit, onOpenPlayer: () -> Unit, onTab: (Tab) -> Unit) {
    val sm = LocalSession.current
    val role by sm.role.collectAsState(); val devices by sm.devices.collectAsState(); val room by sm.room.collectAsState(); val net by sm.net.collectAsState()
    val nearby by sm.nearby.collectAsState(); val quality by sm.quality.collectAsState(); val playing by sm.playing.collectAsState(); val level by sm.viz.level.collectAsState(); val bands by sm.viz.bands.collectAsState()
    val roomName by sm.roomName.collectAsState()
    val track = room?.queue?.getOrNull(room?.index ?: 0)
    Screen(bottomPad = 190) {
        Row(Modifier.fillMaxWidth().padding(top = 22.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(greeting(), style = MaterialTheme.typography.bodyMedium, color = SB.Muted); Text(sm.prefs.deviceName, style = MaterialTheme.typography.titleLarge) }
            Pill(net.label, if (net.wifi) SB.Cyan else SB.Warn)
        }
        Box(Modifier.fillMaxWidth().padding(top = 10.dp), contentAlignment = Alignment.Center) { PulseRings(level = if (playing) level else 0f, active = playing, size = 250.dp) }
        Text("One room.\nOne beat.", style = MaterialTheme.typography.displaySmall, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        Text(if (role == Role.NONE) "Create a room, connect phones, and play the same music together." else "You're in “$roomName”", style = MaterialTheme.typography.bodyMedium, color = SB.Muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
        Spacer(Modifier.height(22.dp))
        if (role == Role.NONE) {
            GradientButton("Create a room", onCreate, Modifier.fillMaxWidth(), Icons.Filled.Add)
            Spacer(Modifier.height(12.dp)); GhostButton("Join a room", onJoin, Modifier.fillMaxWidth(), Icons.Filled.Link)
        } else {
            GlassCard(Modifier.fillMaxWidth(), onClick = { if (track != null) onOpenPlayer() else onTab(Tab.MUSIC) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBadge(if (playing) Icons.Filled.GraphicEq else Icons.Filled.MusicNote, SB.Brand)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) { Text(track?.title ?: "Nothing queued yet", style = MaterialTheme.typography.titleMedium, maxLines = 1); Text(if (track != null) "${track.artist.ifBlank { "Unknown artist" }} · ${devices.size} device${if (devices.size == 1) "" else "s"}" else "Open Music to pick songs", style = MaterialTheme.typography.bodySmall, color = SB.Muted, maxLines = 1) }
                    QualityPill(quality)
                }
                if (playing) { Spacer(Modifier.height(14.dp)); SpectrumBars(bands, Modifier.fillMaxWidth().height(44.dp)) }
            }
        }
        // real, measured stats only
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile("Nearby", nearby.size.toString(), Modifier.weight(1f)); StatTile("In room", if (role == Role.NONE) "—" else devices.size.toString(), Modifier.weight(1f)); StatTile("Sync", quality?.label ?: "—", Modifier.weight(1f), qualityColor(quality))
        }

        if (role == Role.NONE) {
            SectionHeader("Nearby rooms", "Join") { onJoinNearby() }
            if (nearby.isEmpty()) GlassCard(Modifier.fillMaxWidth()) { Text(if (net.wifi) "No rooms found yet. Ask the host to create one on this Wi-Fi, or join with a code." else "Connect to the same Wi-Fi (or a host’s hotspot) to find rooms.", style = MaterialTheme.typography.bodyMedium, color = SB.Muted) }
            else nearby.forEach { r -> NearbyRow(r, onClick = onJoinNearby); Spacer(Modifier.height(8.dp)) }
        }
        val recents = remember(role) { sm.prefs.recents() }
        SectionHeader("Recent sessions")
        if (recents.isEmpty()) GlassCard(Modifier.fillMaxWidth()) { Text("Sessions you host or join appear here.", style = MaterialTheme.typography.bodyMedium, color = SB.Muted) }
        else recents.take(4).forEach { r -> GlassCard(Modifier.fillMaxWidth().padding(bottom = 8.dp), padding = PaddingValues(14.dp)) { Row(verticalAlignment = Alignment.CenterVertically) { Icon(if (r.role == "host") Icons.Filled.Cast else Icons.Filled.Headphones, null, tint = SB.Purple); Spacer(Modifier.width(12.dp)); Column(Modifier.weight(1f)) { Text(r.roomName, style = MaterialTheme.typography.titleMedium, maxLines = 1); Text("${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(r.atMs))} · up to ${r.devices} device${if (r.devices == 1) "" else "s"}", style = MaterialTheme.typography.bodySmall, color = SB.Muted) } } } }
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier, color: Color = SB.Ink) {
    GlassCard(modifier, padding = PaddingValues(14.dp)) { Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = SB.Faint, maxLines = 1); Spacer(Modifier.height(4.dp)); Text(value, style = MaterialTheme.typography.titleMedium, color = color, maxLines = 1) }
}

@Composable
fun NearbyRow(r: RoomAdvert, selected: Boolean = false, onClick: () -> Unit) {
    GlassCard(Modifier.fillMaxWidth(), onClick = onClick, padding = PaddingValues(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Filled.Wifi, SB.Scan, 40); Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) { Text(r.roomName, style = MaterialTheme.typography.titleMedium, maxLines = 1); Text("${r.hostName} · ${r.host}", style = MaterialTheme.typography.bodySmall, color = SB.Muted, maxLines = 1) }
            if (selected) Icon(Icons.Filled.CheckCircle, null, tint = SB.Cyan) else Pill(r.transport, SB.Faint, dot = false)
        }
    }
}

// ============================ Rooms ============================
@Composable
fun RoomsScreen(onCreate: () -> Unit, onJoin: () -> Unit) {
    val sm = LocalSession.current; val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    val role by sm.role.collectAsState(); val join by sm.join.collectAsState(); val roomName by sm.roomName.collectAsState(); val devices by sm.devices.collectAsState()
    val net by sm.net.collectAsState(); val guestState by sm.guestState.collectAsState(); val quality by sm.quality.collectAsState()
    var guestControl by remember { mutableStateOf(sm.prefs.guestsMayControl) }
    Screen("Rooms", "One session, every phone") {
        if (role == Role.NONE || join == null) {
            GlassCard(Modifier.fillMaxWidth()) {
                IconBadge(Icons.Filled.Add, SB.Brand, 52); Spacer(Modifier.height(14.dp))
                Text("Host a room", style = MaterialTheme.typography.titleLarge); Text("Your phone becomes the reference clock and shares the music with everyone who joins on the same Wi-Fi or your hotspot.", style = MaterialTheme.typography.bodyMedium, color = SB.Muted, modifier = Modifier.padding(top = 4.dp, bottom = 16.dp))
                GradientButton("Create room", onCreate, Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(14.dp))
            GlassCard(Modifier.fillMaxWidth()) {
                IconBadge(Icons.Filled.Link, SB.Scan, 52); Spacer(Modifier.height(14.dp))
                Text("Join a room", style = MaterialTheme.typography.titleLarge); Text("Pick a nearby room and enter its 8-character code, or scan the host’s QR.", style = MaterialTheme.typography.bodyMedium, color = SB.Muted, modifier = Modifier.padding(top = 4.dp, bottom = 16.dp))
                GhostButton("Join room", onJoin, Modifier.fillMaxWidth())
            }
            SectionHeader("How phones connect")
            GlassCard(Modifier.fillMaxWidth()) { Text("SyncBeat uses your local network: the same Wi-Fi, or a hotspot one phone creates (you switch it on in system settings; apps cannot do it silently). No account and no cloud. If rooms don’t appear, some Wi-Fi routers isolate devices; use the host’s hotspot instead.", style = MaterialTheme.typography.bodyMedium, color = SB.Muted) }
        } else {
            val j = join!!
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text(if (role == Role.HOST) "HOSTING" else "JOINED", style = MaterialTheme.typography.labelSmall, color = SB.Cyan); Text(roomName, style = MaterialTheme.typography.headlineSmall) }
                    if (role == Role.GUEST) Pill(guestState?.name?.lowercase()?.replaceFirstChar { it.uppercase() } ?: "…", if (guestState == app.syncbeat.room.GuestState.CONNECTED) SB.Good else SB.Warn) else Pill("${net.label} · TCP", SB.Cyan)
                }
                if (role == Role.HOST) {
                    Spacer(Modifier.height(18.dp))
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(24.dp)).background(Color.White).padding(10.dp)) { QrImage(j.toUri(), 270.dp) }
                        Spacer(Modifier.height(14.dp)); Text("ROOM CODE", style = MaterialTheme.typography.labelSmall, color = SB.Faint)
                        Text(j.displayCode, fontFamily = SB.Mono, fontWeight = FontWeight.Black, fontSize = 34.sp, letterSpacing = 3.sp, color = SB.Ink)
                        Text("${net.ip ?: "no address"}:${j.port}", fontFamily = SB.Mono, fontSize = 12.sp, color = SB.Muted)
                        Text("Can't scan? Use “Join a room”, pick this room and type the code.", style = MaterialTheme.typography.bodySmall, color = SB.Faint, modifier = Modifier.padding(top = 6.dp))
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GhostButton("Share link", { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Join my SyncBeat room: ${j.toUri()}"), "Share room")) }, Modifier.weight(1f), Icons.Filled.Share)
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("Anyone with this code or QR can join. Keep it private; it changes every time you create a room.", style = MaterialTheme.typography.bodySmall, color = SB.Faint)
                } else { Spacer(Modifier.height(10.dp)); QualityPill(quality) }
            }
            SectionHeader("Participants · ${devices.size}")
            devices.forEach { d -> DeviceRow(d); Spacer(Modifier.height(8.dp)) }
            if (role == Role.HOST) {
                SectionHeader("Room settings")
                GlassCard(Modifier.fillMaxWidth()) { Row(verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("Guests can control playback", style = MaterialTheme.typography.titleMedium); Text("Off: only you can play, pause and skip.", style = MaterialTheme.typography.bodySmall, color = SB.Muted) }
                    Switch(guestControl, { guestControl = it; sm.setGuestsMayControl(it) }) } }
            }
            Spacer(Modifier.height(18.dp))
            GhostButton(if (role == Role.HOST) "Close room" else "Leave room", { scope.launch { sm.leave() } }, Modifier.fillMaxWidth(), Icons.Filled.Close)
        }
    }
}

@Composable
fun DeviceRow(d: app.syncbeat.session.DeviceUi) {
    GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(platformIcon(d.platform), if (d.isHost) SB.Brand else SB.Scan, 42); Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) { Text(d.name + if (d.isSelf) "  (you)" else "", style = MaterialTheme.typography.titleMedium, maxLines = 1); Text(if (d.isHost) "Host · reference clock" else d.state, style = MaterialTheme.typography.bodySmall, color = SB.Muted) }
            if (!d.isHost) QualityPill(d.quality)
        }
    }
}
fun platformLabel(p: String) = when (p) { "ios" -> "iPhone"; "jvm" -> "Desktop"; "android" -> "Android"; else -> p.replaceFirstChar { it.uppercase() } }
fun platformIcon(p: String) = when (p) { "ios" -> Icons.Filled.PhoneIphone; "jvm" -> Icons.Filled.Laptop; else -> Icons.Filled.PhoneAndroid }

// ============================ Sheets ============================
@Composable
fun CreateRoomSheet(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    val sm = LocalSession.current; var name by remember { mutableStateOf("${sm.prefs.deviceName}'s room") }; val net by sm.net.collectAsState()
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Color(0xFF110C2B), contentColor = SB.Ink) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 36.dp).navigationBarsPadding().imePadding()) {
            Text("Create a room", style = MaterialTheme.typography.headlineSmall); Text("Other phones join with a code or QR.", style = MaterialTheme.typography.bodyMedium, color = SB.Muted, modifier = Modifier.padding(top = 4.dp, bottom = 18.dp))
            OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Room name") }, shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
            Spacer(Modifier.height(14.dp))
            if (!net.wifi) Pill("Not on Wi-Fi: guests must reach this phone (same network or your hotspot)", SB.Warn, dot = false)
            else Text("Network: ${net.label} · ${net.ip}", style = MaterialTheme.typography.bodySmall, color = SB.Muted)
            Spacer(Modifier.height(18.dp)); GradientButton("Create room", { onCreate(name) }, Modifier.fillMaxWidth(), enabled = net.ip != null)
        }
    }
}

@Composable
fun JoinSheet(prefill: JoinInfo?, onDismiss: () -> Unit, onJoined: () -> Unit) {
    val sm = LocalSession.current; val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    val nearby by sm.nearby.collectAsState()
    var code by remember { mutableStateOf(prefill?.code ?: "") }; var selected by remember { mutableStateOf<RoomAdvert?>(null) }; var link by remember { mutableStateOf(prefill) }
    var msg by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(nearby) { if (selected == null && link == null && nearby.size == 1) selected = nearby.first() }
    fun scan() {
        try { GmsBarcodeScanning.getClient(ctx, GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()).startScan()
            .addOnSuccessListener { b -> JoinInfo.parse(b.rawValue ?: "")?.let { link = it; code = it.code; msg = null } ?: run { msg = "That QR is not a SyncBeat room" } }
            .addOnFailureListener { msg = "Scanner unavailable. Type the code instead." } } catch (e: Exception) { msg = "Scanner unavailable. Type the code instead." }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Color(0xFF110C2B), contentColor = SB.Ink) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 36.dp).navigationBarsPadding().imePadding()) {
            Text("Join a room", style = MaterialTheme.typography.headlineSmall); Spacer(Modifier.height(14.dp))
            if (link != null && link!!.hostHint != null) GlassCard(Modifier.fillMaxWidth()) { Text("Room link received", style = MaterialTheme.typography.titleMedium); Text("${link!!.hostHint}:${link!!.port}", fontFamily = SB.Mono, color = SB.Muted, fontSize = 13.sp) }
            else {
                Text("NEARBY ROOMS", style = MaterialTheme.typography.labelSmall, color = SB.Faint)
                Spacer(Modifier.height(8.dp))
                if (nearby.isEmpty()) Text("Searching the network… If nothing appears, scan the host’s QR.", style = MaterialTheme.typography.bodyMedium, color = SB.Muted)
                nearby.forEach { r -> NearbyRow(r, selected?.roomId == r.roomId) { selected = r }; Spacer(Modifier.height(8.dp)) }
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(code, { code = it.uppercase().filter { c -> c.isLetterOrDigit() }.take(8) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Room code") }, placeholder = { Text("XXXX-XXXX") }, visualTransformation = CodeHyphenTransformation,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = KeyboardCapitalization.Characters), shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                textStyle = androidx.compose.ui.text.TextStyle(fontFamily = SB.Mono, fontSize = 20.sp, letterSpacing = 2.sp))
            msg?.let { Text(it, color = SB.Bad, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp)) }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GhostButton("Scan QR", { scan() }, Modifier.weight(1f), Icons.Filled.QrCodeScanner)
                GradientButton("Join", {
                    val c = JoinInfo.normalizeCode(code)
                    when {
                        c == null -> msg = "Enter the 8-character code"
                        link?.hostHint != null -> { sm.joinRoom(link!!.copy(code = c), link!!.hostHint!!, link!!.port); onJoined() }
                        selected != null -> { sm.joinRoom(JoinInfo(selected!!.roomId, c), selected!!.host, selected!!.port); onJoined() }
                        else -> msg = "Pick a nearby room or scan its QR"
                    }
                }, Modifier.weight(1f))
            }
        }
    }
}

/** Shows XXXX-XXXX while the real text stays unhyphenated, so the cursor never jumps (re-formatting the value itself put typed characters in front of the 5th one). */
object CodeHyphenTransformation : androidx.compose.ui.text.input.VisualTransformation {
    override fun filter(text: androidx.compose.ui.text.AnnotatedString): androidx.compose.ui.text.input.TransformedText {
        val raw = text.text; val shown = if (raw.length > 4) raw.substring(0, 4) + "-" + raw.substring(4) else raw
        val map = object : androidx.compose.ui.text.input.OffsetMapping {
            override fun originalToTransformed(offset: Int) = if (offset > 4) offset + 1 else offset
            override fun transformedToOriginal(offset: Int) = (if (offset > 4) offset - 1 else offset).coerceIn(0, raw.length)
        }
        return androidx.compose.ui.text.input.TransformedText(androidx.compose.ui.text.AnnotatedString(shown), map)
    }
}
