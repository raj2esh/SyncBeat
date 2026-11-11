package app.syncbeat.room

import app.syncbeat.core.*
import app.syncbeat.net.*
import app.syncbeat.playback.StartPlanner
import app.syncbeat.playback.Timeline
import app.syncbeat.protocol.*
import app.syncbeat.security.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

data class DeviceView(val info: DeviceInfo, val connected: Boolean, val status: Msg.Status?, val lastSeenUs: Long, val isHost: Boolean = false)

/**
 * The room host: authenticates guests, owns the timeline, schedules coordinated starts, serves track bytes.
 * There is no fixed participant limit; concurrent track transfers are bounded instead so a burst of joiners cannot starve playback.
 */
class HostSession(
    private val scope: CoroutineScope,
    private val clock: MicroClock,
    val joinInfo: JoinInfo,
    val roomName: String,
    private val hostDevice: DeviceInfo,
    private val tracks: (String) -> TrackSource?,
    private val localPlayer: SyncPlayer? = null,
    var guestsMayControl: Boolean = false,
    maxConcurrentTransfers: Int = 8
) {
    private class Link(val conn: FrameConnection, var info: DeviceInfo, var status: Msg.Status? = null, var lastSeenUs: Long = 0, var readyTracks: MutableSet<String> = HashSet()) {
        /** Live audio queue: if a guest's network stalls, its oldest packets are dropped rather than delaying everyone else. */
        val liveQ = kotlinx.coroutines.channels.Channel<ByteArray>(64, kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    }
    // Copy-on-write: readers (UI flows, planners, broadcasts) take the current snapshot; writers replace it under [lock].
    @kotlin.concurrent.Volatile private var links: Map<String, Link> = emptyMap()
    private val lock = kotlinx.coroutines.sync.Mutex()
    private val key = Handshake.pairingKey(joinInfo.roomId, joinInfo.code)
    private val limiter = JoinRateLimiter()
    private val transfers = Semaphore(maxConcurrentTransfers)
    private var listener: TcpListener? = null
    private var seq = 0L
    private var epoch = 0L
    val sessionId = Hex.encode(secureRandomBytes(8))
    private val _devices = MutableStateFlow<List<DeviceView>>(listOf(DeviceView(hostDevice, true, null, 0, true)))
    val devices: StateFlow<List<DeviceView>> = _devices
    private val _state = MutableStateFlow(RoomState(0, emptyList(), 0, false, 0, 0))
    val state: StateFlow<RoomState> = _state
    val events = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val port: Int get() = listener?.port ?: 0
    private var timeline = Timeline.STOPPED
    private var pendingNextSeq = -1L
    private var closed = false
    @kotlin.concurrent.Volatile private var liveStart: Msg.LiveStart? = null
    private var liveSeq = 0L
    private val _liveActive = MutableStateFlow(false); val liveActive: StateFlow<Boolean> = _liveActive

    suspend fun start(bindPort: Int = 0) {
        val l = TcpListener.bind(scope, "0.0.0.0", bindPort); listener = l
        scope.launch { l.accept().collect { c -> scope.launch { serve(c) } } }
        scope.launch { while (isActive && !closed) { delay(250); tick() } }
    }

    // ---------------- connection handling ----------------
    private suspend fun serve(conn: FrameConnection) {
        var link: Link? = null
        try {
            val hello = withTimeout(5000) { conn.receiveMsg() } as? Msg.Hello ?: return reject(conn, "expected hello")
            if (!limiter.allowed(conn.remote, clock.nowMicros())) return reject(conn, "too many attempts")
            if (hello.v != PROTOCOL_VERSION) return reject(conn, "unsupported protocol version")
            if (hello.roomId != joinInfo.roomId) { limiter.failed(conn.remote, clock.nowMicros()); return reject(conn, "wrong room") }
            val nonceG = try { Hex.decode(hello.nonce) } catch (e: Exception) { return reject(conn, "bad nonce") }
            if (nonceG.size != 16) return reject(conn, "bad nonce")
            val nonceH = Handshake.newNonce()
            conn.sendMsg(Msg.Challenge(Hex.encode(nonceH), Hex.encode(Handshake.hostProof(key, joinInfo.roomId, nonceH, nonceG))))
            val auth = withTimeout(5000) { conn.receiveMsg() } as? Msg.Auth ?: return reject(conn, "expected auth")
            val expected = Handshake.guestProof(key, hello.deviceId, nonceG, nonceH)
            val got = try { Hex.decode(auth.proof) } catch (e: Exception) { ByteArray(0) }
            if (!constantTimeEquals(expected, got)) { limiter.failed(conn.remote, clock.nowMicros()); return reject(conn, "authentication failed") }
            limiter.succeeded(conn.remote)
            conn.install(Handshake.hostCipher(key, nonceG, nonceH)); conn.markConnected()
            val info = DeviceInfo(hello.deviceId, hello.name.take(40), hello.platform.take(16), conn.transportName, 0)
            link = lock.withLock2 { links[info.id]?.let { old -> scope.launch { old.conn.close() } }; Link(conn, info, null, clock.nowMicros()).also { links = links + (info.id to it) } }
            conn.sendMsg(Msg.Welcome(sessionId, hostDevice.id, rosterList(), _state.value, clock.nowMicros(), roomName))
            val lk = link; scope.launch { try { for (b in lk.liveQ) lk.conn.send(Kind.LIVE, b) } catch (_: Exception) {} }
            liveStart?.let { conn.sendMsg(it) }              // a guest joining mid-movie starts hearing it at once
            publishDevices(); events.tryEmit("joined:${info.name}")
            broadcast(Msg.Roster(rosterList()), except = info.id)
            readLoop(link)
        } catch (e: CancellationException) { throw e } catch (e: Exception) { /* connection ended */ }
        finally { link?.liveQ?.close(); link?.let { lk -> lock.withLock2 { if (links[lk.info.id] === lk) links = links - lk.info.id }; events.tryEmit("left:${lk.info.name}"); publishDevices(); broadcast(Msg.Roster(rosterList())) }; conn.close() }
    }

    private suspend fun reject(c: FrameConnection, why: String) { try { c.sendMsg(Msg.Reject(why)) } catch (_: Exception) {}; c.close() }

    private suspend fun readLoop(link: Link) {
        val conn = link.conn
        while (true) {
            val (kind, payload) = conn.receive() ?: break
            link.lastSeenUs = clock.nowMicros()
            if (kind != Kind.CONTROL) continue
            val m = try { decodeMsg(payload) } catch (e: Exception) { continue }
            when (m) {
                is Msg.Ping -> { val t2 = clock.nowMicros(); conn.sendMsg(Msg.Pong(m.id, m.t1, t2, clock.nowMicros())) }
                is Msg.Status -> { link.status = m.copy(deviceId = link.info.id); publishDevices() }
                is Msg.Ready -> { link.readyTracks.add(m.trackId) }
                is Msg.Want -> scope.launch { serveWant(link, m) }
                is Msg.Request -> if (guestsMayControl) handleGuestRequest(m) else conn.sendMsg(Msg.Reject("controls are host-only"))
                is Msg.Leave -> return
                else -> {}
            }
        }
    }

    private suspend fun serveWant(link: Link, w: Msg.Want) {
        val src = tracks(w.trackId)
        if (src == null) { link.conn.sendMsg(Msg.NoData(w.trackId, "unknown track")); return }
        transfers.withPermit {
            try {
                val th = AudioChunk.hashOf(w.trackId); var off = w.offset; val end = minOf(src.info.sizeBytes, w.offset + w.length)
                while (off < end) { val n = minOf(AUDIO_CHUNK.toLong(), end - off).toInt(); link.conn.send(Kind.AUDIO, AudioChunk(th, off, src.read(off, n)).encode()); off += n }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { /* guest will re-request after reconnect */ }
        }
    }

    private suspend fun handleGuestRequest(r: Msg.Request) {
        when (r.kind) { "play" -> play(); "pause" -> pause(); "seek" -> seek(r.positionMs * 1000); "next" -> skipTo(_state.value.index + 1); "prev" -> skipTo(_state.value.index - 1) }
    }

    // ---------------- controls ----------------
    private fun hostNow() = clock.nowMicros()
    private fun nextSeq() = ++seq
    private fun peers(): List<StartPlanner.Peer> = links.values.map { StartPlanner.Peer(((it.status?.clockUncertaintyUs ?: 20_000) * 2).coerceAtLeast(2_000), 200) }
    private fun current(): TrackInfo? = _state.value.queue.getOrNull(_state.value.index)
    fun currentPositionUs(): Long = timeline.positionAt(hostNow())

    suspend fun setQueue(queue: List<TrackInfo>, index: Int = 0) {
        val s = nextSeq(); timeline = Timeline(false, hostNow(), 0)
        _state.value = _state.value.copy(queue = queue, index = index.coerceIn(0, (queue.size - 1).coerceAtLeast(0)), playing = false, positionUs = 0, anchorHostUs = hostNow(), seq = s)
        broadcast(Msg.SetQueue(s, queue, _state.value.index))
        localPlayer?.let { }
    }

    /** Waits (bounded) until every connected guest reports the track buffered enough to start; late guests simply join mid-track. */
    suspend fun awaitReady(trackId: String, timeoutMs: Long = 6000): Boolean {
        var waited = 0L
        while (waited < timeoutMs) { if (lock.withLock2 { links.values.all { trackId in it.readyTracks } }) return true; delay(100); waited += 100 }
        return false
    }

    suspend fun play(positionUs: Long? = null) {
        val tr = current() ?: return
        val pos = (positionUs ?: timeline.positionAt(hostNow())).coerceIn(0, tr.durationMs * 1000)
        if (!timeline.playing) awaitReady(tr.id, 5000)
        val lead = StartPlanner.leadTimeUs(peers()); val start = hostNow() + lead
        val s = nextSeq(); timeline = Timeline(true, start, pos)
        _state.value = _state.value.copy(playing = true, positionUs = pos, anchorHostUs = start, seq = s)
        val cmd = Msg.PlayAt(s, tr.id, pos, start); broadcast(cmd); localPlayer?.apply(cmd)
    }
    suspend fun pause() {
        val pos = timeline.positionAt(hostNow()); val at = hostNow() + 150_000; val s = nextSeq()
        timeline = Timeline(false, at, timeline.positionAt(at)); val p = timeline.anchorPositionUs
        _state.value = _state.value.copy(playing = false, positionUs = p, anchorHostUs = at, seq = s)
        val cmd = Msg.PauseAt(s, p, at); broadcast(cmd); localPlayer?.apply(cmd)
    }
    suspend fun seek(positionUs: Long) { if (timeline.playing) play(positionUs) else { val tr = current() ?: return; val s = nextSeq(); timeline = Timeline(false, hostNow(), positionUs); _state.value = _state.value.copy(positionUs = positionUs, anchorHostUs = hostNow(), seq = s); val c = Msg.PauseAt(s, positionUs, hostNow()); broadcast(c); localPlayer?.apply(c) } }
    suspend fun skipTo(index: Int) {
        val q = _state.value.queue; if (q.isEmpty()) return
        val i = ((index % q.size) + q.size) % q.size
        _state.value = _state.value.copy(index = i); timeline = Timeline(false, hostNow(), 0)
        broadcast(Msg.SetQueue(nextSeq(), q, i)); val wasPlaying = true; if (wasPlaying) play(0)
    }
    suspend fun stop() { val s = nextSeq(); timeline = Timeline.STOPPED; _state.value = _state.value.copy(playing = false, positionUs = 0, seq = s); val c = Msg.Stop(s); broadcast(c); localPlayer?.apply(c) }
    suspend fun setRepeat(mode: String) { val s = nextSeq(); _state.value = _state.value.copy(repeat = mode, seq = s); broadcast(Msg.Mode(s, mode, _state.value.shuffle)) }
    /** Live fine-tune of one guest's sound delay (host listens, nudges until aligned). */
    suspend fun setGuestLatency(deviceId: String, calibrationMs: Int) { val l = links[deviceId] ?: return; try { l.conn.sendMsg(Msg.SetLatency(deviceId, calibrationMs.coerceIn(-300, 300))) } catch (_: Exception) {} }
    suspend fun setGuestVolume(deviceId: String, volume: Float, muted: Boolean) { broadcast(Msg.SetVolume(nextSeq(), deviceId, volume, muted)) }
    suspend fun kick(deviceId: String) { val l = lock.withLock2 { links[deviceId] } ?: return; try { l.conn.sendMsg(Msg.Kick(deviceId)) } catch (_: Exception) {}; l.conn.close() }

    /** Auto-advance: schedule the next track to begin exactly when the current ends (gapless intent). */
    private suspend fun tick() {
        val st = _state.value; val tr = current() ?: return
        if (!timeline.playing) return
        val endHost = timeline.anchorHostUs + (tr.durationMs * 1000 - timeline.anchorPositionUs)
        val remaining = endHost - hostNow()
        if (remaining < StartPlanner.leadTimeUs(peers()) + 1_000_000 && pendingNextSeq < st.seq) {
            val q = st.queue; val next = if (st.index + 1 < q.size) st.index + 1 else if (st.repeat == "all") 0 else -1
            pendingNextSeq = st.seq
            if (next < 0) { if (remaining < -500_000) stop(); return }
            val s = nextSeq(); val nt = q[next]
            _state.value = st.copy(index = next, positionUs = 0, anchorHostUs = endHost, seq = s); timeline = Timeline(true, endHost, 0)
            broadcast(Msg.SetQueue(s, q, next)); val s2 = nextSeq(); _state.value = _state.value.copy(seq = s2)
            val cmd = Msg.PlayAt(s2, nt.id, 0, endHost); broadcast(cmd); localPlayer?.apply(cmd)
        }
    }

    // ---------------- live audio (system audio of any app -> guests) ----------------
    /** Current host time; capture code stamps each PCM frame with it. */
    fun hostNowUs(): Long = clock.nowMicros()
    suspend fun startLive(sampleRate: Int = 48_000, channels: Int = 2, targetLatencyMs: Int = 250) {
        val m = Msg.LiveStart(sampleRate, channels, targetLatencyMs.coerceIn(60, 2000)); liveStart = m; liveSeq = 0; _liveActive.value = true; broadcast(m)
    }
    /** Called from the capture thread for every ~20 ms of audio. Never blocks: slow guests just lose their oldest packets. */
    fun sendLive(pcm: ByteArray, captureHostUs: Long) {
        if (liveStart == null) return
        val body = LivePacket(liveSeq++, captureHostUs, pcm).encode()
        for (l in links.values) l.liveQ.trySend(body)
    }
    suspend fun stopLive() { liveStart = null; _liveActive.value = false; broadcast(Msg.LiveStop) }

    // ---------------- helpers ----------------
    private fun rosterList(): List<DeviceInfo> = listOf(hostDevice) + links.values.map { it.info }
    private fun publishDevices() { _devices.value = listOf(DeviceView(hostDevice, true, null, 0, true)) + links.values.map { DeviceView(it.info, true, it.status, it.lastSeenUs) } }
    private suspend fun broadcast(m: Msg, except: String? = null) {
        val targets = lock.withLock2 { links.values.filter { it.info.id != except } }
        coroutineScope { for (l in targets) launch { try { l.conn.sendMsg(m) } catch (_: Exception) {} } }
    }
    suspend fun close() { closed = true; liveStart = null; try { broadcast(Msg.Leave) } catch (_: Exception) {}; lock.withLock2 { links.values.toList() }.forEach { it.conn.close() }; listener?.close() }
}

internal suspend inline fun <T> kotlinx.coroutines.sync.Mutex.withLock2(block: () -> T): T { lock(); try { return block() } finally { unlock() } }
