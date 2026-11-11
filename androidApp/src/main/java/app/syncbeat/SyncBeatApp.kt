package app.syncbeat

import android.app.Application
import app.syncbeat.session.SessionManager

class SyncBeatApp : Application() {
    lateinit var session: SessionManager
    override fun onCreate() { super.onCreate(); session = SessionManager(this) }
}
