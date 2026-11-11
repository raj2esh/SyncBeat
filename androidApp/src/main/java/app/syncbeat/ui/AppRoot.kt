package app.syncbeat.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.syncbeat.security.JoinInfo
import app.syncbeat.session.Role
import app.syncbeat.session.SessionManager
import app.syncbeat.ui.components.*
import app.syncbeat.ui.screens.*
import app.syncbeat.ui.theme.SB
import kotlinx.coroutines.launch

enum class Tab(val label: String, val icon: ImageVector) { HOME("Home", Icons.Filled.Home), ROOMS("Rooms", Icons.Filled.Groups), MUSIC("Music", Icons.Filled.LibraryMusic), DEVICES("Devices", Icons.Filled.Devices), PROFILE("Profile", Icons.Filled.Person) }

val LocalSession = staticCompositionLocalOf<SessionManager> { error("no session") }

@OptIn(ExperimentalMaterial3Api::class)
@android.annotation.SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")   // insets are handled per screen (status bar) and by the bottom bar
@Composable
fun AppRoot(sm: SessionManager, deepLink: JoinInfo?, consumeLink: () -> Unit, setReduce: (Boolean) -> Unit) {
    var tab by remember { mutableStateOf(Tab.HOME) }
    var showPlayer by remember { mutableStateOf(false) }
    var showCreate by remember { mutableStateOf(false) }
    var showJoin by remember { mutableStateOf(false) }
    var joinPrefill by remember { mutableStateOf<JoinInfo?>(null) }
    val snack = remember { SnackbarHostState() }; val scope = rememberCoroutineScope()
    val role by sm.role.collectAsState(); val room by sm.room.collectAsState(); val err by sm.error.collectAsState()
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun ensureNotif() { if (Build.VERSION.SDK_INT >= 33) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS) }

    LaunchedEffect(err) { err?.let { snack.showSnackbar(it); sm.clearError() } }
    LaunchedEffect(deepLink) { if (deepLink != null) { joinPrefill = deepLink; showJoin = true; consumeLink() } }
    LaunchedEffect(Unit) { sm.events.collect { snack.showSnackbar(when { it.startsWith("joined:") -> "${it.removePrefix("joined:")} joined"; it.startsWith("left:") -> "${it.removePrefix("left:")} left"; else -> it }) } }
    val haveTrack = room?.queue?.getOrNull(room?.index ?: 0) != null && role != Role.NONE

    CompositionLocalProvider(LocalSession provides sm) {
        AuroraBackground {
          Surface(color = Color.Transparent, contentColor = SB.Ink) {
            Scaffold(containerColor = Color.Transparent, snackbarHost = { SnackbarHost(snack, Modifier.padding(bottom = 150.dp)) }) { _ ->
                Box(Modifier.fillMaxSize()) {
                    AnimatedContent(tab, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) }, label = "tab") { t ->
                        when (t) {
                            Tab.HOME -> HomeScreen(onCreate = { showCreate = true }, onJoin = { joinPrefill = null; showJoin = true }, onJoinNearby = { joinPrefill = null; showJoin = true }, onOpenPlayer = { showPlayer = true }, onTab = { tab = it })
                            Tab.ROOMS -> RoomsScreen(onCreate = { showCreate = true }, onJoin = { joinPrefill = null; showJoin = true })
                            Tab.MUSIC -> MusicScreen(onNeedRoom = { showCreate = true }, onOpenPlayer = { showPlayer = true })
                            Tab.DEVICES -> DevicesScreen()
                            Tab.PROFILE -> ProfileScreen(setReduce)
                        }
                    }
                    Column(Modifier.align(Alignment.BottomCenter)) {
                        AnimatedVisibility(haveTrack && !showPlayer, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) { MiniPlayer(onOpen = { showPlayer = true }) }
                        BottomBar(tab) { tab = it }
                    }
                    AnimatedVisibility(showPlayer, enter = slideInVertically(tween(320)) { it } + fadeIn(), exit = slideOutVertically(tween(260)) { it } + fadeOut()) { PlayerScreen(onClose = { showPlayer = false }) }
                }
            }
          }
        }
        if (showCreate) CreateRoomSheet(onDismiss = { showCreate = false }, onCreate = { name -> ensureNotif(); scope.launch { sm.createRoom(name); showCreate = false; tab = Tab.ROOMS } })
        if (showJoin) JoinSheet(prefill = joinPrefill, onDismiss = { showJoin = false }, onJoined = { showJoin = false; tab = Tab.ROOMS; ensureNotif() })
    }
}

@Composable
private fun BottomBar(tab: Tab, onTab: (Tab) -> Unit) {
    NavigationBar(containerColor = Color(0xFF090620), tonalElevation = 0.dp, modifier = Modifier.navigationBarsPadding().height(72.dp)) {
        Tab.entries.forEach { t ->
            NavigationBarItem(tab == t, { onTab(t) }, { Icon(t.icon, t.label) }, label = { Text(t.label, style = androidx.compose.material3.MaterialTheme.typography.labelSmall) },
                colors = NavigationBarItemDefaults.colors(selectedIconColor = SB.Magenta, selectedTextColor = SB.Ink, indicatorColor = Color(0x33A855F7), unselectedIconColor = SB.Faint, unselectedTextColor = SB.Faint))
        }
    }
}
