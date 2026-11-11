package app.syncbeat.session

import android.content.Context
import android.os.Build
import app.syncbeat.core.Hex
import app.syncbeat.core.secureRandomBytes
import org.json.JSONArray
import org.json.JSONObject

data class RecentSession(val roomName: String, val role: String, val atMs: Long, val tracks: Int, val devices: Int)

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("syncbeat", Context.MODE_PRIVATE)
    val deviceId: String get() = sp.getString("deviceId", null) ?: Hex.encode(secureRandomBytes(8)).also { sp.edit().putString("deviceId", it).apply() }
    var deviceName: String get() = sp.getString("deviceName", null) ?: (Build.MODEL ?: "Android"); set(v) { sp.edit().putString("deviceName", v.trim().take(32).ifBlank { Build.MODEL }).apply() }
    var onboarded: Boolean get() = sp.getBoolean("onboarded", false); set(v) { sp.edit().putBoolean("onboarded", v).apply() }
    var guestsMayControl: Boolean get() = sp.getBoolean("guestControl", false); set(v) { sp.edit().putBoolean("guestControl", v).apply() }
    var reduceMotion: Boolean get() = sp.getBoolean("reduceMotion", false); set(v) { sp.edit().putBoolean("reduceMotion", v).apply() }
    fun recents(): List<RecentSession> = try { val a = JSONArray(sp.getString("recents", "[]")); (0 until a.length()).map { val o = a.getJSONObject(it); RecentSession(o.getString("n"), o.getString("r"), o.getLong("t"), o.optInt("k"), o.optInt("d")) } } catch (e: Exception) { emptyList() }
    fun addRecent(r: RecentSession) { val l = (listOf(r) + recents()).take(10); sp.edit().putString("recents", JSONArray().also { a -> l.forEach { a.put(JSONObject().put("n", it.roomName).put("r", it.role).put("t", it.atMs).put("k", it.tracks).put("d", it.devices)) } }.toString()).apply() }
    fun clearRecents() { sp.edit().remove("recents").apply() }
}
