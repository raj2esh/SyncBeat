package app.syncbeat.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import app.syncbeat.MainActivity
import app.syncbeat.R
import app.syncbeat.SyncBeatApp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine

/** Keeps the process (and therefore the room) alive while the screen is off. Shows what is actually happening. */
class SyncService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    override fun onBind(i: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("room", "Active room", NotificationManager.IMPORTANCE_LOW).apply { description = "Shown while a SyncBeat room is active" })
        startFg(build("SyncBeat room active", "Tap to open"))
        val sm = (application as SyncBeatApp).session
        scope.launch { combine(sm.roomName, sm.devices, sm.role) { n, d, r -> Triple(n, d.size, r) }.collect { (n, c, r) -> nm.notify(1, build(if (r == Role.HOST) "Hosting $n" else "In $n", "$c device${if (c == 1) "" else "s"} connected")) } }
    }
    private fun build(title: String, text: String): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, "room").setSmallIcon(android.R.drawable.ic_media_play).setContentTitle(title).setContentText(text).setContentIntent(pi).setOngoing(true).setOnlyAlertOnce(true).build()
    }
    private fun startFg(n: Notification) { if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(1, n) }
    override fun onStartCommand(i: Intent?, f: Int, s: Int) = START_NOT_STICKY
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
