package app.syncbeat.room

import app.syncbeat.audio.ChunkPlanner
import app.syncbeat.core.*
import app.syncbeat.net.*
import app.syncbeat.playback.*
import app.syncbeat.protocol.*
import app.syncbeat.security.*
import app.syncbeat.sync.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.math.min

enum class GuestState { CONNECTING, SYNCING, CONNECTED, RECONNECTING, ENDED }

class GuestSession(
    private val scope: CoroutineScope,
    private val localClock: MicroClock,
    private val device: DeviceInfo,
    private val join: JoinInfo,
    private val hostAddress: String,
    private val hostPort: Int,
    private val port: PlayerPort,
    private val storageFactory: (TrackInfo) -> TrackStorage,
    private val latency: () -> LatencyProfile = { LatencyProfile() },
    private val maxTrackBytes: Long = 256L * 1024 * 1024,
    private val log: (String) -> Unit = {},
    private val observeOnly: () -> Boolean = { false },
    /** Called when the host changes this device's calibration (ms). The platform stores it; the session then re-aligns playback. */
    private val onSetLatency: (Int) -> Unit = {},
    private val calibrationMs: () -> Int = { 0 },
    private val livePort: LivePort? = null
) {
    private val _liveActive = MutableStateFlow(false); val liveActive: StateFlow<Boolean> = _liveActive
    private var playout: LivePlayout? = null; private var liveJob: Job? = null
    val liveDropped: Long get() = playout?.dropped ?: 0
    val livePlayed: Long get() = playout?.played ?: 0
    val liveErrorUs: Long get() = playout?.lastErrorUs ?: 0
    private val estimator = ClockEstimator()
    private val key = Handshake.pairingKey(join.roomId, join.code)
    private val _state = MutableStateFlow(GuestState.CONNECTING); val state: StateFlow<GuestState> = _state
    private val _endReason = MutableStateFlow<String?>(null); val endReason: StateFlow<String?> = _endReason
    private val _roomName = MutableStateFlow(""); val roomName: StateFlow<String> = _roomName
    private val _roster = MutableStateFlow<List<DeviceInfo>>(emptyList()); val roster: StateFlow<List<DeviceInfo>> = _roster
    private val _room = MutableStateFlow<RoomState?>(null); val room: StateFlow<RoomState?> = _room
    val buffers = HashMap<String, TrackBuffer>()
    private var conn: FrameConnection? = null
    private var mainJob: Job? = null
    private var reconnectAttempts = 0
    @kotlin.concurrent.Volatile var reconnects = 0; private set
    private var pingId = 0L; private val pingSent = HashMap<Long, Long>()
    private val schedule = ProbeSchedule()
    private val planner = ChunkPlanner()
    private var inFlight = 0L
    private var fetchJob: Job? = null
    private var hostDeviceId: String? = null
    private var sessionId: String? = null
    private val sentReady = HashSet<String>()
    @kotlin.concurrent.Volatile private var leaving = false
    var lastRoundTripUs: Long? = null; private set

    fun clockEstimate(): ClockEstimate? = estimator.estimate()
    private fun hostNow(): Long? = estimator.estimate()?.hostFor(localClock.nowMicros())
    private fun localFor(h: Long): Long? = estimator.estimate()?.localFor(h)

    val player = SyncPlayer(scope, localClock, ::hostNow, ::localFor, port, { buffers[it] }, latency, log = log, observeOnly = observeOnly)

    fun start() { player.start(); mainJob = scope.launch { runForever() } }
    suspend fun leave() { leaving = true; try { conn?.sendMsg(Msg.Leave) } catch (_: Exception) {}; mainJob?.cancel(); stopLive(); conn?.close(); player.shutdown(); _state.value = GuestState.ENDED }
    /** Test/diagnostic hook: abruptly drop the TCP connection to simulate a network failure. */
    suspend fun dropConnection() { conn?.close() }

    private suspend fun runForever() {
        while (scope.isActive && !leaving) {
            val ok = try { runOnce() } catch (e: CancellationException) { throw e } catch (e: Exception) { log("session ended: ${e::class.simpleName}: ${e.message}"); false }
            if (leaving || _state.value == GuestState.ENDED) break
            _state.value = GuestState.RECONNECTING; reconnectAttempts++; reconnects++
            val backoff = min(8000L, 400L * (1L shl min(reconnectAttempts - 1, 5))) + (secureRandomBytes(1)[0].toInt() and 0x7F)   // exponential + jitter
            if (reconnectAttempts > 60) { end("could not reconnect"); break }
            delay(backoff)
        }
    }

    private fun end(reason: String) { _endReason.value = reason; _state.value = GuestState.ENDED }

    private suspend fun runOnce(): Boolean {
        _state.value = if (reconnectAttempts == 0) GuestState.CONNECTING else GuestState.RECONNECTING
        val c = TcpConnector.connect(scope, hostAddress, hostPort); conn = c
        try {
            val nonceG = Handshake.newNonce()
            c.sendMsg(Msg.Hello(PROTOCOL_VERSION, join.roomId, device.id, device.name, device.platform, Hex.encode(nonceG)))
            val ch = withTimeout(5000) { c.receiveMsg() }
            if (ch is Msg.Reject) { end(ch.reason); return false }
            ch as? Msg.Challenge ?: return false
            val nonceH = Hex.decode(ch.nonce)
            // the host must prove it knows the secret BEFORE we reveal our own proof
            if (!constantTimeEquals(Hex.decode(ch.proof), Handshake.hostProof(key, join.roomId, nonceH, nonceG))) { end("host failed authentication (wrong code?)"); return false }
            c.sendMsg(Msg.Auth(Hex.encode(Handshake.guestProof(key, device.id, nonceG, nonceH))))
            c.install(Handshake.guestCipher(key, nonceG, nonceH))
            val w = withTimeout(6000) { c.receiveMsg() }
            if (w is Msg.Reject) { end(w.reason); return false }
            w as? Msg.Welcome ?: return false
            c.markConnected(); reconnectAttempts = 0; inFlight = 0; sentReady.clear(); pingSent.clear(); schedule.reset()
            hostDeviceId = w.hostDeviceId; sessionId = w.sessionId; _roomName.value = w.roomName; _roster.value = w.roster
            _state.value = GuestState.SYNCING
            applyRoomState(w.state, fromWelcome = true)
            coroutineScope {
                launch { clockLoop(c) }; launch { statusLoop(c) }; launch { fetchLoop(c) }
                readLoop(c)
                this.coroutineContext.cancelChildren()
            }
            return true
        } finally { c.close() }
    }

    private suspend fun readLoop(c: FrameConnection) {
        while (true) {
            val (kind, payload) = c.receive() ?: return
            if (kind == Kind.AUDIO) { onChunk(c, payload); continue }
            if (kind == Kind.LIVE) { LivePacket.decode(payload)?.let { playout?.offer(it) }; continue }
            val m = try { decodeMsg(payload) } catch (e: Exception) { continue }
            when (m) {
                is Msg.Pong -> { val t4 = localClock.nowMicros(); pingSent.remove(m.id); val s = ClockSample(m.t1, m.t2, m.t3, t4); estimator.add(s); lastRoundTripUs = s.delayUs
                    if (_state.value == GuestState.SYNCING && estimator.estimate()?.let { it.samplesUsed >= 3 } == true) _state.value = GuestState.CONNECTED }
                is Msg.Roster -> _roster.value = m.devices
                is Msg.SetQueue -> if (player.gate.check(m.seq) == CommandGate.Verdict.ACCEPT) { player.gate.accept(m.seq); _room.value = (_room.value ?: RoomState(0, emptyList(), 0, false, 0, 0)).copy(queue = m.queue, index = m.index, seq = m.seq); ensureTracks(m.queue, m.index) }
                is Msg.PlayAt, is Msg.PauseAt, is Msg.Stop -> {
                    if (m is Msg.PlayAt) { val q = _room.value?.queue.orEmpty(); val i = q.indexOfFirst { it.id == m.trackId }; if (i >= 0) { _room.value = _room.value?.copy(index = i, playing = true, positionUs = m.positionUs, anchorHostUs = m.startHostUs); ensureTracks(q, i) } }
                    if (m is Msg.PauseAt) _room.value = _room.value?.copy(playing = false, positionUs = m.positionUs, anchorHostUs = m.atHostUs)
                    if (m is Msg.Stop) _room.value = _room.value?.copy(playing = false, positionUs = 0)
                    player.apply(m)
                }
                is Msg.Mode -> if (player.gate.accept(m.seq)) _room.value = _room.value?.copy(repeat = m.repeat, shuffle = m.shuffle)
                is Msg.SetLatency -> if (m.deviceId == device.id) { onSetLatency(m.calibrationMs.coerceIn(-300, 300)); player.resync() }
                is Msg.SetVolume -> if (m.deviceId == null || m.deviceId == device.id) { player.volume = m.volume; player.muted = m.muted; port.setVolume(m.volume, m.muted) }
                is Msg.LiveStart -> startLive(m)
                is Msg.LiveStop -> stopLive()
                is Msg.Kick -> { leaving = true; end("removed by host"); return }
                is Msg.Reject -> {}
                is Msg.Leave -> { end("host closed the room"); leaving = true; return }
                is Msg.NoData -> {}
                else -> {}
            }
        }
    }

    private fun startLive(m: Msg.LiveStart) {
        val lp = livePort ?: return
        stopLive()
        lp.open(m.sampleRate, m.channels)
        val po = LivePlayout(m.targetLatencyMs * 1000L); playout = po; _liveActive.value = true
        liveJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                val now = localClock.nowMicros()
                var p = po.poll(now, ::localFor, lp.bufferedUs(), lp.outputLatencyUs(), calibrationMs() * 1000L)
                while (p != null) { lp.write(p.pcm); p = po.poll(localClock.nowMicros(), ::localFor, lp.bufferedUs(), lp.outputLatencyUs(), calibrationMs() * 1000L) }
                delay(3)
            }
        }
    }
    private fun stopLive() { liveJob?.cancel(); liveJob = null; if (playout != null) { playout = null; livePort?.close() }; _liveActive.value = false }

    private suspend fun clockLoop(c: FrameConnection) {
        while (true) {
            val id = ++pingId; val t1 = localClock.nowMicros(); pingSent[id] = t1
            try { c.sendMsg(Msg.Ping(id, t1)) } catch (e: Exception) { return }
            val est = estimator.estimate()
            delay(schedule.nextDelayMs(est?.uncertaintyUs, est?.driftPpm ?: 0.0))
        }
    }

    private suspend fun statusLoop(c: FrameConnection) {
        while (true) {
            delay(1500)
            val est = estimator.estimate()
            val audible = port.audiblePositionUs()
            val expected = hostNow()?.let { player.timeline.positionAt(it) }
            val st = Msg.Status(device.id, player.state.value, audible ?: 0, expected ?: 0, player.lastErrorUs ?: 0, port.bufferedMs(), est?.uncertaintyUs ?: -1, est?.driftPpm ?: 0.0, player.rate.toFloat(), calibrationMs())
            try { c.sendMsg(st) } catch (e: Exception) { return }
        }
    }

    // ---------------- data plane ----------------
    private fun applyRoomState(s: RoomState, fromWelcome: Boolean) {
        _room.value = s
        ensureTracks(s.queue, s.index)
        val cur = s.queue.getOrNull(s.index)
        if (fromWelcome) player.adopt(cur?.id, s.playing, s.positionUs, s.anchorHostUs, s.seq)
    }

    private fun ensureTracks(queue: List<TrackInfo>, index: Int) {
        // current track first, then the rest in play order
        val order = (queue.indices).sortedBy { (it - index + queue.size) % maxOf(queue.size, 1) }
        for (i in order) { val t = queue[i]; if (t.sizeBytes in 1..maxTrackBytes && buffers[t.id] == null) buffers[t.id] = TrackBuffer(t, storageFactory(t)) }
    }

    private suspend fun fetchLoop(c: FrameConnection) {
        while (true) {
            var requested = false
            val room = _room.value
            val order = room?.queue?.let { q -> q.indices.sortedBy { (it - (room.index) + q.size) % q.size } } ?: emptyList()
            for (i in order) {
                val t = room!!.queue[i]; val b = buffers[t.id] ?: continue
                if (b.ranges.complete || b.corrupt) continue
                val posUs = if (player.timeline.playing) hostNow()?.let { player.timeline.positionAt(it) } ?: 0L else player.timeline.anchorPositionUs
                val playByte = if (t.durationMs > 0) (t.sizeBytes.toDouble() * posUs / (t.durationMs * 1000.0)).toLong().coerceIn(0, t.sizeBytes) else 0L
                val req = planner.next(b.ranges, if (t.id == player.currentTrackId) playByte else 0L, inFlight)
                if (req != null) { inFlight += req[1]; try { c.sendMsg(Msg.Want(t.id, req[0], req[1])) } catch (e: Exception) { return }; requested = true }
                break   // finish the nearest track before starting the next
            }
            if (!requested) { delay(60); if (inFlight > 0 && stalled()) inFlight = 0 } else yield()
        }
    }
    private var lastChunkAt = 0L
    private fun stalled() = localClock.nowMicros() - lastChunkAt > 3_000_000

    private suspend fun onChunk(c: FrameConnection, payload: ByteArray) {
        val ch = AudioChunk.decode(payload) ?: return            // CRC failure: drop, the gap gets re-requested
        val b = buffers.values.firstOrNull { AudioChunk.hashOf(it.info.id) == ch.trackHash } ?: return
        if (ch.offset + ch.data.size > b.info.sizeBytes) return
        lastChunkAt = localClock.nowMicros()
        inFlight = (inFlight - ch.data.size).coerceAtLeast(0)
        b.storage.write(ch.offset, ch.data); b.ranges.add(ch.offset, ch.offset + ch.data.size)
        if (b.readyToPlay() && sentReady.add(b.info.id)) c.sendMsg(Msg.Ready(b.info.id, player.gate.lastSeq, b.fraction, 100))
        if (b.ranges.complete && !b.verified) {
            val ok = withContext(Dispatchers.Default) { Hex.encode(Sha256.digest(b.storage.readAll())) == b.info.sha256 }
            if (ok) b.verified = true else { b.corrupt = true; b.ranges.let { }; buffers.remove(b.info.id); ensureTracks(_room.value?.queue.orEmpty(), _room.value?.index ?: 0) }
        }
    }

    // ---------------- guest-initiated controls (only honoured if the host allows) ----------------
    suspend fun request(kind: String, positionMs: Long = 0) { try { conn?.sendMsg(Msg.Request(kind, positionMs)) } catch (_: Exception) {} }
}
