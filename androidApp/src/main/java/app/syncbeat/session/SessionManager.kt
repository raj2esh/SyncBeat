package app.syncbeat.session

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.PowerManager
import androidx.core.content.ContextCompat
import app.syncbeat.audio.*
import app.syncbeat.core.MicroClock
import app.syncbeat.core.SystemMicroClock
import app.syncbeat.library.ContentTrackSource
import app.syncbeat.library.LibraryTrack
import app.syncbeat.library.LocalLibrary
import app.syncbeat.net.AndroidDiscovery
import app.syncbeat.net.RoomAdvert
import app.syncbeat.playback.LatencyProfile
import app.syncbeat.protocol.DeviceInfo
import app.syncbeat.protocol.RoomState
import app.syncbeat.protocol.TrackInfo
import app.syncbeat.room.*
import app.syncbeat.security.JoinInfo
import app.syncbeat.sync.SyncQuality
import app.syncbeat.sync.SyncQualityRater
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File

enum class Role { NONE, HOST, GUEST }

data class DeviceUi(
    val id: String, val name: String, val platform: String, val isHost: Boolean, val isSelf: Boolean, val connection: String,
    val quality: SyncQuality?, val driftUs: Long?, val clockUncertaintyUs: Long?, val clockDriftPpm: Double?, val bufferMs: Long?, val state: String, val rate: Float?, val calibrationMs: Int? = null
)
data class NetUi(val wifi: Boolean, val ip: String?, val label: String)

/** Application-scoped owner of the current room (as host or guest). UI observes its flows; nothing here is simulated. */
class SessionManager(private val app: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val clock: MicroClock = SystemMicroClock
    val prefs = Prefs(app); val library = LocalLibrary(app); val latency = LatencyPrefs(app)
    val discovery = AndroidDiscovery(app, scope)
    val viz = VisualizerSink()

    private val _role = MutableStateFlow(Role.NONE); val role: StateFlow<Role> = _role
    private val _join = MutableStateFlow<JoinInfo?>(null); val join: StateFlow<JoinInfo?> = _join
    private val _roomName = MutableStateFlow(""); val roomName: StateFlow<String> = _roomName
    private val _devices = MutableStateFlow<List<DeviceUi>>(emptyList()); val devices: StateFlow<List<DeviceUi>> = _devices
    private val _room = MutableStateFlow<RoomState?>(null); val room: StateFlow<RoomState?> = _room
    private val _guestState = MutableStateFlow<GuestState?>(null); val guestState: StateFlow<GuestState?> = _guestState
    private val _error = MutableStateFlow<String?>(null); val error: StateFlow<String?> = _error
    private val _net = MutableStateFlow(NetUi(false, null, "Offline")); val net: StateFlow<NetUi> = _net
    private val _quality = MutableStateFlow<SyncQuality?>(null); val quality: StateFlow<SyncQuality?> = _quality
    private val _diag = MutableStateFlow<Diagnostics?>(null); val diag: StateFlow<Diagnostics?> = _diag
    private val _playing = MutableStateFlow(false); val playing: StateFlow<Boolean> = _playing
    private val _event = MutableSharedFlow<String>(extraBufferCapacity = 16); val events = _event.asSharedFlow()

    data class Diagnostics(val offsetUs: Long?, val uncertaintyUs: Long?, val driftPpm: Double?, val rttUs: Long?, val errorUs: Long?, val rate: Double, val samples: Int, val rejected: Int, val reconnects: Int, val state: String)

    private var host: HostSession? = null; private var guest: GuestSession? = null
    private var port: ExoPlayerPort? = null; private var hostPlayer: SyncPlayer? = null
    private val hostBuffers = HashMap<String, TrackBuffer>()
    private var adv: AutoCloseable? = null
    private var jobs = mutableListOf<Job>()
    private var lanCallback: ConnectivityManager.NetworkCallback? = null

    /**
     * Rooms live on the local network, which is often a hotspot or router WITHOUT internet. Android then marks that Wi-Fi "unvalidated",
     * prefers mobile data and may even drop the Wi-Fi, so LAN sockets silently go nowhere (found on a Samsung: the phone could not reach
     * a peer 1 hop away). While in a room we request the Wi-Fi/Ethernet network explicitly (no internet capability required), keep it up and
     * bind this process to it. Mobile data is not needed or used for room traffic.
     */
    private suspend fun bindLan() {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (lanCallback != null) return
        val ready = kotlinx.coroutines.CompletableDeferred<Network?>()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { try { cm.bindProcessToNetwork(network) } catch (_: Exception) {}; ready.complete(network) }
            override fun onLost(network: Network) { try { cm.bindProcessToNetwork(null) } catch (_: Exception) {} }
        }
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        try { cm.requestNetwork(req, cb); lanCallback = cb } catch (e: Exception) { android.util.Log.w("SyncBeat", "requestNetwork failed: ${e.message}"); return }
        val n = withTimeoutOrNull(3000) { ready.await() }
        android.util.Log.i("SyncBeat", "LAN network bound=${n != null}")
    }
    private fun unbindLan() {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        lanCallback?.let { try { cm.unregisterNetworkCallback(it) } catch (_: Exception) {} }; lanCallback = null
        try { cm.bindProcessToNetwork(null) } catch (_: Exception) {}
    }
    private var wifiLock: WifiManager.WifiLock? = null; private var wakeLock: PowerManager.WakeLock? = null
    private var startedAt = 0L; private var maxDevices = 0

    init { watchNetwork(); discovery.startDiscovery() }

    val nearby: StateFlow<List<RoomAdvert>> get() = discovery.rooms
    private fun newPort() = ExoPlayerPort(app, clock, viz, latency).also { port = it }
    private fun profile() = LatencyProfile(port?.reportedLatencyUs() ?: 0, latency.calibrationUs())

    // ---------------- host ----------------
    suspend fun createRoom(name: String): JoinInfo {
        leave()
        bindLan()
        val ip = AndroidDiscovery.localIp() ?: "127.0.0.1"
        val base = JoinInfo(JoinInfo.newRoomId(), JoinInfo.newCode(), ip, 0)
        val p = newPort()
        val player = SyncPlayer(scope, clock, { clock.nowMicros() }, { it }, p, { id -> hostBuffer(id) }, ::profile).also { it.start() }; hostPlayer = player
        val self = DeviceInfo(prefs.deviceId, prefs.deviceName, "android")
        val hs = HostSession(scope, clock, base, name.ifBlank { "${prefs.deviceName}'s room" }, self, { id -> library.find(id)?.let { ContentTrackSource(app, it.info, Uri.parse(it.uri)) } }, player, prefs.guestsMayControl)
        hs.start(); host = hs
        val join = base.copy(port = hs.port); _join.value = join; _roomName.value = hs.roomName; _role.value = Role.HOST; startedAt = System.currentTimeMillis(); maxDevices = 1
        adv = discovery.advertiseRoom(RoomAdvert(join.roomId, hs.roomName, prefs.deviceName, ip, hs.port, "tcp"))
        jobs += scope.launch { hs.devices.collect { list -> maxDevices = maxOf(maxDevices, list.size); _devices.value = list.map { dv -> toUi(dv) } } }
        jobs += scope.launch { hs.state.collect { _room.value = it; _playing.value = it.playing } }
        jobs += scope.launch { hs.events.collect { _event.tryEmit(it) } }
        jobs += scope.launch { while (isActive) { delay(500); _diag.value = Diagnostics(0, 0, 0.0, null, 0, 1.0, 0, 0, 0, "reference clock"); _quality.value = SyncQuality.EXCELLENT } }
        acquireLocks(); startService(); return join
    }

    private fun hostBuffer(id: String): TrackBuffer? = hostBuffers[id] ?: library.find(id)?.let { lt ->
        TrackBuffer(lt.info, UriStorage(app, Uri.parse(lt.uri), lt.info.sizeBytes)).also { it.ranges.add(0, lt.info.sizeBytes); hostBuffers[id] = it }
    }

    private fun toUi(d: DeviceView): DeviceUi {
        val s = d.status; val unc = s?.clockUncertaintyUs?.takeIf { it >= 0 }
        val q = if (d.isHost) null else SyncQualityRater.rate(unc != null, unc ?: 0, s?.driftUs.takeIf { s?.state == "playing" }, (s?.rate ?: 1f) != 1f)
        return DeviceUi(d.info.id, d.info.name, d.info.platform, d.isHost, d.info.id == prefs.deviceId, d.info.transport, if (s == null && !d.isHost) null else q, s?.driftUs.takeIf { s?.state == "playing" }, unc, s?.driftPpm, s?.bufferMs, if (d.isHost) "reference" else (s?.state ?: "connecting"), s?.rate, s?.calibrationMs)
    }

    suspend fun setQueue(tracks: List<LibraryTrack>, index: Int = 0) { host?.setQueue(tracks.map { it.info }, index) }
    suspend fun play() { if (role.value == Role.HOST) host?.play() else guest?.request("play") }
    suspend fun pause() { if (role.value == Role.HOST) host?.pause() else guest?.request("pause") }
    suspend fun seek(ms: Long) { if (role.value == Role.HOST) host?.seek(ms * 1000) else guest?.request("seek", ms) }
    suspend fun next() { if (role.value == Role.HOST) host?.skipTo((room.value?.index ?: 0) + 1) else guest?.request("next") }
    suspend fun previous() { if (role.value == Role.HOST) host?.skipTo((room.value?.index ?: 0) - 1) else guest?.request("prev") }
    suspend fun setRepeat(all: Boolean) { host?.setRepeat(if (all) "all" else "off") }
    /** Shuffle = reorder the remaining queue once (kept simple and predictable). */
    suspend fun shuffleQueue(library: List<LibraryTrack>) { val cur = room.value?.queue?.getOrNull(room.value?.index ?: 0)?.id; val rest = library.filter { it.info.id != cur }.shuffled(); host?.setQueue((listOfNotNull(cur?.let { id -> library.firstOrNull { it.info.id == id } }) + rest).map { it.info }, 0) }
    suspend fun stopPlayback() { host?.stop() }
    suspend fun kick(id: String) { host?.kick(id) }
    /** Host: nudge a guest's sound delay live. */
    suspend fun setGuestLatency(id: String, ms: Int) { host?.setGuestLatency(id, ms) }
    /** This phone: set own calibration and apply it immediately (re-aligns a playing guest; the host plays from the reference clock). */
    fun setOwnLatency(ms: Int) { latency.setCalibrationUs(ms * 1000L); guest?.player?.resync(); hostPlayer?.resync() }
    suspend fun setGuestVolume(id: String, v: Float, muted: Boolean) { host?.setGuestVolume(id, v, muted) }
    fun setGuestsMayControl(v: Boolean) { prefs.guestsMayControl = v; host?.guestsMayControl = v }

    /** Current playback position in microseconds on the room timeline. */
    fun positionUs(): Long = when (role.value) {
        Role.HOST -> host?.currentPositionUs() ?: 0
        Role.GUEST -> guest?.let { g -> g.clockEstimate()?.hostFor(clock.nowMicros())?.let { g.player.timeline.positionAt(it) } } ?: 0
        else -> 0
    }

    // ---------------- guest ----------------
    fun joinRoom(join: JoinInfo, address: String, port: Int) {
        scope.launch {
            leave(); _error.value = null
            bindLan()
            val p = newPort(); val self = DeviceInfo(prefs.deviceId, prefs.deviceName, "android")
            val cacheDir = File(app.cacheDir, "tracks").apply { deleteRecursively(); mkdirs() }
            val g = GuestSession(scope, clock, self, join, address, port, p, { t -> FileStorage(File(cacheDir, t.id), t.sizeBytes) }, ::profile, log = { android.util.Log.i("SyncBeat", it) }, onSetLatency = { ms -> latency.setCalibrationUs(ms * 1000L) }, calibrationMs = { (latency.calibrationUs() / 1000).toInt() }, observeOnly = { app.getSharedPreferences("dev", Context.MODE_PRIVATE).let { it.getBoolean("enabled", false) && it.getBoolean("observeOnly", false) } })
            guest = g; _join.value = join; _roomName.value = "Joining…"; _role.value = Role.GUEST; startedAt = System.currentTimeMillis()
            g.start()
            jobs += scope.launch { g.state.collect { _guestState.value = it; if (it == GuestState.ENDED) { _error.value = g.endReason.value ?: "Disconnected"; leave() } } }
            jobs += scope.launch { g.room.collect { _room.value = it; _playing.value = it?.playing == true } }
            jobs += scope.launch { g.roster.collect { r -> maxDevices = maxOf(maxDevices, r.size) } }
            jobs += scope.launch { g.roomName.collect { n -> if (n.isNotBlank()) _roomName.value = n } }
            jobs += scope.launch { while (isActive) { delay(500); refreshGuestUi(g) } }
            acquireLocks(); startService()
        }
    }

    private fun refreshGuestUi(g: GuestSession) {
        val est = g.clockEstimate(); val q = g.player.quality(est?.uncertaintyUs)
        _quality.value = if (g.state.value == GuestState.CONNECTED || g.state.value == GuestState.SYNCING) q else SyncQuality.UNSYNCED
        android.util.Log.i("SyncBeat", "sync q=${q.label} state=${g.state.value} offset=${est?.offsetUs?.toLong()}us unc=${est?.uncertaintyUs}us drift=${est?.driftPpm?.let { "%.1f".format(it) }}ppm rtt=${g.lastRoundTripUs}us err=${g.player.lastErrorUs}us rate=${"%.4f".format(g.player.rate)} samples=${est?.samplesUsed}/${est?.totalSamples} reconnects=${g.reconnects}")
        _diag.value = Diagnostics(est?.offsetUs?.toLong(), est?.uncertaintyUs, est?.driftPpm, g.lastRoundTripUs, g.player.lastErrorUs, g.player.rate, est?.samplesUsed ?: 0, 0, g.reconnects, g.state.value.name.lowercase())
        _devices.value = g.roster.value.map { d -> val self = d.id == prefs.deviceId; val isHost = d.platform != "" && d.id == g.roster.value.firstOrNull()?.id
            DeviceUi(d.id, d.name, d.platform, isHost, self, d.transport, if (self) q else null, if (self) g.player.lastErrorUs else null, if (self) est?.uncertaintyUs else null, if (self) est?.driftPpm else null, if (self) port?.bufferedMs() else null, if (self) g.player.state.value else if (isHost) "reference" else "member", if (self) g.player.rate.toFloat() else null) }
    }

    // ---------------- lifecycle ----------------
    suspend fun leave() {
        if (role.value == Role.NONE && host == null && guest == null) return
        val r = role.value
        jobs.forEach { it.cancel() }; jobs.clear()
        if (r != Role.NONE && startedAt > 0) prefs.addRecent(RecentSession(_roomName.value.ifBlank { "Room" }, r.name.lowercase(), startedAt, _room.value?.queue?.size ?: 0, maxDevices))
        try { adv?.close() } catch (_: Exception) {}; adv = null
        try { host?.close() } catch (_: Exception) {}; try { guest?.leave() } catch (_: Exception) {}
        hostPlayer?.shutdown(); port?.stop(); port?.release()
        host = null; guest = null; hostPlayer = null; port = null; hostBuffers.values.forEach { it.storage.delete() }; hostBuffers.clear()
        File(app.cacheDir, "tracks").deleteRecursively()
        _role.value = Role.NONE; _join.value = null; _devices.value = emptyList(); _room.value = null; _guestState.value = null; _quality.value = null; _diag.value = null; _playing.value = false; startedAt = 0
        unbindLan(); viz.clear(); releaseLocks(); app.stopService(Intent(app, SyncService::class.java))
    }
    fun clearError() { _error.value = null }

    private fun startService() { try { ContextCompat.startForegroundService(app, Intent(app, SyncService::class.java)) } catch (_: Exception) {} }
    private fun acquireLocks() {
        val wm = app.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifiLock = wm.createWifiLock(if (android.os.Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF, "syncbeat").apply { setReferenceCounted(false); acquire() }
        wakeLock = (app.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "syncbeat:room").apply { setReferenceCounted(false); acquire(6 * 3600_000L) }
    }
    private fun releaseLocks() { try { wifiLock?.let { if (it.isHeld) it.release() }; wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}; wifiLock = null; wakeLock = null }

    private fun watchNetwork() {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        fun update() {
            val all = cm.allNetworks.mapNotNull { cm.getNetworkCapabilities(it) }
            val wifi = all.any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }; val eth = all.any { it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) }
            val ip = AndroidDiscovery.localIp()
            _net.value = NetUi(wifi || eth || ip != null, ip, when { wifi -> "Wi-Fi"; eth -> "Ethernet"; ip != null -> "Local network"; else -> "No local network" })
        }
        update()
        try { cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() { override fun onAvailable(n: android.net.Network) = update(); override fun onLost(n: android.net.Network) = update(); override fun onCapabilitiesChanged(n: android.net.Network, c: NetworkCapabilities) = update() }) } catch (_: Exception) {}
    }
}
