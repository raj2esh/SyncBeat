@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.syncbeat.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.syncbeat.library.LibraryTrack
import app.syncbeat.protocol.TrackInfo
import app.syncbeat.session.Role
import app.syncbeat.ui.*
import app.syncbeat.ui.components.*
import app.syncbeat.ui.theme.SB
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun rememberPositionMs(): State<Long> { val sm = LocalSession.current; return produceState(0L) { while (true) { value = sm.positionUs() / 1000; delay(200) } } }

@Composable
fun Artwork(track: LibraryTrack?, size: Int, corner: Int = 14) {
    val sm = LocalSession.current
    val bmp by produceState<android.graphics.Bitmap?>(null, track?.info?.id) { value = track?.let { withContext(Dispatchers.IO) { sm.library.artwork(it) } } }
    Box(Modifier.size(size.dp).clip(RoundedCornerShape(corner.dp)).background(Brush.linearGradient(listOf(Color(0xFF3B1A78), Color(0xFFA21CAF)))), contentAlignment = Alignment.Center) {
        if (bmp != null) Image(bmp!!.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) else Icon(Icons.Filled.MusicNote, null, tint = Color(0xCCFFFFFF), modifier = Modifier.size((size * 0.45).dp))
    }
}

@Composable
fun MusicScreen(onNeedRoom: () -> Unit, onOpenPlayer: () -> Unit) {
    val sm = LocalSession.current; val scope = rememberCoroutineScope()
    val lib by sm.library.tracks.collectAsState(); val role by sm.role.collectAsState(); val room by sm.room.collectAsState(); val playing by sm.playing.collectAsState()
    var importing by remember { mutableStateOf<Pair<Int, Int>?>(null) }; var note by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch { val n = sm.library.import(uris) { d, t -> importing = d to t }; importing = null; note = if (n == 0) "No new playable audio found" else "Added $n track${if (n == 1) "" else "s"}" }
    }
    val cur = room?.queue?.getOrNull(room?.index ?: 0)
    Screen("Music", "${lib.size} track${if (lib.size == 1) "" else "s"} on this phone") {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 10.dp)) {
            GradientButton("Import music", { picker.launch(arrayOf("audio/*")) }, Modifier.weight(1f), Icons.Filled.FolderOpen)
        }
        // Built-in click track (every 0.5 s) to line phones up by ear with the sound-delay nudges on the Devices tab.
        val ctx = androidx.compose.ui.platform.LocalContext.current
        TextButton({ scope.launch { val f = withContext(Dispatchers.IO) { java.io.File(ctx.filesDir, "calibration").apply { mkdirs() }.let { d -> java.io.File(d, "Calibration beat.wav").also { out -> if (!out.exists()) ctx.assets.open("calibration_beat.wav").use { i -> out.outputStream().use { o -> i.copyTo(o) } } } } }
            val n = sm.library.import(listOf(android.net.Uri.fromFile(f))); note = if (n > 0) "Added the calibration beat. Play it, then fine-tune each phone in Devices." else "The calibration beat is already in your library." } }, Modifier.padding(top = 4.dp)) { Icon(Icons.Filled.Tune, null); Spacer(Modifier.width(8.dp)); Text("Add calibration beat (click track)") }
        importing?.let { (d, t) -> Spacer(Modifier.height(10.dp)); LinearProgressIndicator(progress = { if (t == 0) 0f else d / t.toFloat() }, Modifier.fillMaxWidth(), color = SB.Magenta); Text("Reading ${d + 1} of $t (hashing each file so all phones can verify it)", style = MaterialTheme.typography.bodySmall, color = SB.Muted) }
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = SB.Cyan, modifier = Modifier.padding(top = 8.dp)) }
        if (role == Role.NONE) { Spacer(Modifier.height(14.dp)); GlassCard(Modifier.fillMaxWidth(), onClick = onNeedRoom) { Row(verticalAlignment = Alignment.CenterVertically) { IconBadge(Icons.Filled.Groups, SB.Brand, 40); Spacer(Modifier.width(12.dp)); Column { Text("Start a room to play together", style = MaterialTheme.typography.titleMedium); Text("Tap to create one", style = MaterialTheme.typography.bodySmall, color = SB.Muted) } } } }
        else if (role == Role.GUEST) { Spacer(Modifier.height(14.dp)); GlassCard(Modifier.fillMaxWidth()) { Text("The host chooses what plays. Tracks stream to this phone over the room’s network and are verified before playback.", style = MaterialTheme.typography.bodyMedium, color = SB.Muted) } }
        if (cur != null) { SectionHeader("Now playing"); val lt = lib.firstOrNull { it.info.id == cur.id }
            GlassCard(Modifier.fillMaxWidth(), onClick = onOpenPlayer) { Row(verticalAlignment = Alignment.CenterVertically) { Artwork(lt, 56); Spacer(Modifier.width(14.dp)); Column(Modifier.weight(1f)) { Text(cur.title, style = MaterialTheme.typography.titleMedium, maxLines = 1); Text(cur.artist.ifBlank { "Unknown artist" }, style = MaterialTheme.typography.bodySmall, color = SB.Muted, maxLines = 1) }; Icon(if (playing) Icons.Filled.GraphicEq else Icons.Filled.Pause, null, tint = SB.Magenta) } } }
        SectionHeader("Library")
        if (lib.isEmpty()) EmptyState(Icons.Filled.LibraryMusic, "No music yet", "Import songs with the system file picker. They stay on this phone; only people in your room receive them, and only while the room is open.")
        lib.forEachIndexed { i, t ->
            val isCur = cur?.id == t.info.id
            GlassCard(Modifier.fillMaxWidth().padding(bottom = 8.dp), onClick = {
                when (role) { Role.HOST -> scope.launch { sm.setQueue(lib, i); delay(300); sm.play() }; Role.NONE -> onNeedRoom(); Role.GUEST -> note = "Only the host can choose tracks" }
            }, padding = PaddingValues(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Artwork(t, 48); Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) { Text(t.info.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, color = if (isCur) SB.Magenta else SB.Ink); Text("${t.info.artist.ifBlank { "Unknown artist" }} · ${fmtTime(t.info.durationMs)} ${t.info.mime.substringAfter('/').takeIf { it.isNotBlank() && it != "*" }?.let { "· " + it.removePrefix("x-").uppercase() } ?: ""}", style = MaterialTheme.typography.bodySmall, color = SB.Muted, maxLines = 1) }
                    IconButton({ sm.library.remove(t.info.id) }) { Icon(Icons.Filled.Delete, "Remove from library", tint = SB.Faint) }
                }
            }
        }
    }
}

@Composable
fun MiniPlayer(onOpen: () -> Unit) {
    val sm = LocalSession.current; val scope = rememberCoroutineScope()
    val room by sm.room.collectAsState(); val playing by sm.playing.collectAsState(); val quality by sm.quality.collectAsState(); val lib by sm.library.tracks.collectAsState(); val level by sm.viz.level.collectAsState()
    val cur = room?.queue?.getOrNull(room?.index ?: 0) ?: return
    val pos by rememberPositionMs()
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).clip(RoundedCornerShape(22.dp)).background(Color(0xF2201650)).clickable(onClick = onOpen)) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(lib.firstOrNull { it.info.id == cur.id }, 44, 12); Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) { Text(cur.title, style = MaterialTheme.typography.titleMedium, maxLines = 1); Row(verticalAlignment = Alignment.CenterVertically) { Box(Modifier.size(7.dp).clip(CircleShape).background(qualityColor(quality))); Spacer(Modifier.width(6.dp)); Text("${quality?.label ?: "Connecting"} · ${cur.artist.ifBlank { "Unknown" }}", style = MaterialTheme.typography.bodySmall, color = SB.Muted, maxLines = 1) } }
            IconButton({ scope.launch { if (playing) sm.pause() else sm.play() } }, Modifier.size(46.dp).clip(CircleShape).background(SB.Brand)) { Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Play", tint = Color.White) }
        }
        LinearProgressIndicator(progress = { if (cur.durationMs <= 0) 0f else (pos.toFloat() / cur.durationMs).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().height(3.dp), color = SB.Magenta, trackColor = Color(0x22FFFFFF))
    }
}

@Composable
fun PlayerScreen(onClose: () -> Unit) {
    val sm = LocalSession.current; val scope = rememberCoroutineScope()
    val room by sm.room.collectAsState(); val playing by sm.playing.collectAsState(); val quality by sm.quality.collectAsState(); val lib by sm.library.tracks.collectAsState()
    val devices by sm.devices.collectAsState(); val role by sm.role.collectAsState(); val level by sm.viz.level.collectAsState(); val bands by sm.viz.bands.collectAsState(); val roomName by sm.roomName.collectAsState()
    val cur = room?.queue?.getOrNull(room?.index ?: 0); val pos by rememberPositionMs()
    var dragging by remember { mutableStateOf<Float?>(null) }
    val isHost = role == Role.HOST
    AuroraBackground { Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClose) { Icon(Icons.Filled.KeyboardArrowDown, "Close player", tint = SB.Ink, modifier = Modifier.size(32.dp)) }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) { Text("PLAYING IN", style = MaterialTheme.typography.labelSmall, color = SB.Faint); Text(roomName, style = MaterialTheme.typography.titleMedium, maxLines = 1) }
                Spacer(Modifier.size(48.dp))
            }
            Spacer(Modifier.weight(0.5f))
            Box(contentAlignment = Alignment.Center) { PulseRings(if (playing) level else 0f, playing, 330.dp); Artwork(lib.firstOrNull { it.info.id == cur?.id }, 150, 75) }
            Spacer(Modifier.weight(0.4f))
            Text(cur?.title ?: "Nothing playing", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, maxLines = 2)
            Text(cur?.artist?.ifBlank { "Unknown artist" } ?: "", style = MaterialTheme.typography.bodyLarge, color = SB.Muted)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Pill("${devices.size} device${if (devices.size == 1) "" else "s"}", SB.Cyan); QualityPill(quality) }
            Spacer(Modifier.height(14.dp))
            if (playing) SpectrumBars(bands, Modifier.fillMaxWidth().height(54.dp)) else IdleWave(Modifier.fillMaxWidth().height(54.dp))
            val dur = (cur?.durationMs ?: 1L).coerceAtLeast(1)
            Slider(dragging ?: (pos.toFloat() / dur).coerceIn(0f, 1f), { dragging = it }, Modifier.fillMaxWidth(), enabled = isHost && cur != null,
                onValueChangeFinished = { dragging?.let { v -> scope.launch { sm.seek((v * dur).toLong()) } }; dragging = null },
                colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = SB.Magenta, inactiveTrackColor = Color(0x33FFFFFF)))
            Row(Modifier.fillMaxWidth()) { Text(fmtTime(dragging?.let { (it * dur).toLong() } ?: pos), style = MaterialTheme.typography.bodySmall, color = SB.Muted); Spacer(Modifier.weight(1f)); Text(fmtTime(dur), style = MaterialTheme.typography.bodySmall, color = SB.Muted) }
            Spacer(Modifier.height(8.dp))
            val canControl = isHost
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                IconButton({ scope.launch { sm.shuffleQueue(lib) } }, enabled = canControl) { Icon(Icons.Filled.Shuffle, "Shuffle", tint = if (canControl) SB.Ink else SB.Faint) }
                IconButton({ scope.launch { sm.previous() } }, enabled = canControl) { Icon(Icons.Filled.SkipPrevious, "Previous", tint = if (canControl) SB.Ink else SB.Faint, modifier = Modifier.size(34.dp)) }
                IconButton({ scope.launch { if (playing) sm.pause() else sm.play() } }, Modifier.size(78.dp).clip(CircleShape).background(Color.White), enabled = canControl || role != Role.NONE) { Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Play", tint = Color(0xFF1B0B3A), modifier = Modifier.size(40.dp)) }
                IconButton({ scope.launch { sm.next() } }, enabled = canControl) { Icon(Icons.Filled.SkipNext, "Next", tint = if (canControl) SB.Ink else SB.Faint, modifier = Modifier.size(34.dp)) }
                val rep = room?.repeat == "all"
                IconButton({ scope.launch { sm.setRepeat(!rep) } }, enabled = canControl) { Icon(Icons.Filled.Repeat, "Repeat", tint = if (rep) SB.Magenta else if (canControl) SB.Ink else SB.Faint) }
            }
            if (!isHost) Text("The host controls playback.", style = MaterialTheme.typography.bodySmall, color = SB.Faint, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.weight(0.3f))
        }
    } }
}
