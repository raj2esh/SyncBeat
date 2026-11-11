package app.syncbeat

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import app.syncbeat.security.JoinInfo
import kotlinx.coroutines.launch
import app.syncbeat.ui.AppRoot
import app.syncbeat.ui.theme.SyncBeatTheme

class MainActivity : ComponentActivity() {
    private var pendingLink by mutableStateOf<JoinInfo?>(null)
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen(); super.onCreate(savedInstanceState); enableEdgeToEdge()
        pendingLink = linkFrom(intent)
        debugImport(intent)
        val sm = (application as SyncBeatApp).session
        setContent {
            var reduce by remember { mutableStateOf(sm.prefs.reduceMotion) }
            SyncBeatTheme(reduce) { AppRoot(sm, pendingLink, { pendingLink = null }, { reduce = it; sm.prefs.reduceMotion = it }) }
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); linkFrom(intent)?.let { pendingLink = it }; debugImport(intent) }
    /** Debug builds only: `am start -n ... --es debug_import /path/in/app/files` imports every audio file in that folder (used for screenshots/tests). */
    private fun debugImport(i: Intent?) {
        if (!BuildConfig.DEBUG) return
        val dir = i?.getStringExtra("debug_import") ?: return
        val sm = (application as SyncBeatApp).session
        sm.scope.launch { val files = java.io.File(dir).listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: return@launch; sm.library.import(files.map { android.net.Uri.fromFile(it) }) }
    }
    private fun linkFrom(i: Intent?): JoinInfo? = i?.data?.toString()?.let { JoinInfo.parse(it) }
}
