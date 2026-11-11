package app.syncbeat.room

import app.syncbeat.core.MicroClock
import app.syncbeat.playback.*
import app.syncbeat.protocol.Msg
import app.syncbeat.protocol.TrackInfo
import app.syncbeat.sync.SyncQuality
import app.syncbeat.sync.SyncQualityRater
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs

/**
 * Applies the room timeline to a local [PlayerPort]. Used identically by the host (identity clock mapping) and by guests (estimated mapping).
 * Commands are sequenced; every command is idempotent and older ones can never override newer state.
 */
class SyncPlayer(
    private val scope: CoroutineScope,
    private val localClock: MicroClock,
    private val hostNow: () -> Long?,
    private val localFor: (Long) -> Long?,
    val port: PlayerPort,
    private val buffers: (String) -> TrackBuffer?,
    private val latency: () -> LatencyProfile = { LatencyProfile() },
    cfg: DriftConfig = DriftConfig(),
    private val log: (String) -> Unit = {},
    /** Developer aid: measure and log the playback error but never correct it, to see raw sensor behaviour. */
    private val observeOnly: () -> Boolean = { false }
) {
    val gate = CommandGate()
    @kotlin.concurrent.Volatile var timeline: Timeline = Timeline.STOPPED; private set
    @kotlin.concurrent.Volatile var currentTrackId: String? = null; private set
    private val drift = DriftController(cfg)
    private var job: Job? = null
    private var loop: Job? = null
    @kotlin.concurrent.Volatile var started = false; private set
    private var lastCorrectionUs = Long.MIN_VALUE / 2
    private val _state = MutableStateFlow("idle"); val state: StateFlow<String> = _state
    @kotlin.concurrent.Volatile var lastErrorUs: Long? = null; private set
    var volume = 1f; var muted = false

    fun start() { if (loop == null) loop = scope.launch { while (isActive) { delay(400); tick() } } }
    fun shutdown() { loop?.cancel(); job?.cancel(); port.stop() }

    private suspend fun awaitHostClock(timeoutMs: Long = 5000): Boolean { var t = 0L; while (hostNow() == null && t < timeoutMs) { delay(50); t += 50 }; return hostNow() != null }

    /** Entry point for every playback command. Returns true if it was applied (not stale/duplicate). */
    fun apply(cmd: Msg): Boolean {
        val seq = when (cmd) { is Msg.PlayAt -> cmd.seq; is Msg.PauseAt -> cmd.seq; is Msg.Stop -> cmd.seq; else -> return false }
        if (!gate.accept(seq)) return false
        job?.cancel()
        when (cmd) {
            is Msg.PlayAt -> { timeline = Timeline(true, cmd.startHostUs, cmd.positionUs); currentTrackId = cmd.trackId; job = scope.launch { runPlay(cmd) } }
            is Msg.PauseAt -> { timeline = Timeline(false, cmd.atHostUs, cmd.positionUs); job = scope.launch { runPause(cmd) } }
            is Msg.Stop -> { timeline = Timeline.STOPPED; started = false; port.stop(); _state.value = "stopped" }
            else -> {}
        }
        return true
    }

    /** Join/rejoin: adopt the room's current timeline without needing the original command. */
    fun adopt(trackId: String?, playing: Boolean, positionUs: Long, anchorHostUs: Long, seq: Long) {
        if (seq < gate.lastSeq) return
        gate.reset(seq)
        if (trackId == null) return
        if (playing) { timeline = Timeline(true, anchorHostUs, positionUs); currentTrackId = trackId; job?.cancel(); job = scope.launch { runPlay(Msg.PlayAt(seq, trackId, positionUs, anchorHostUs)) } }
        else { timeline = Timeline(false, anchorHostUs, positionUs); currentTrackId = trackId }
    }

    private suspend fun runPlay(c: Msg.PlayAt) {
        _state.value = "preparing"; started = false
        var waited = 0
        var buf = buffers(c.trackId)
        while ((buf == null || !buf.readyToPlay()) && waited < 60_000) { delay(100); waited += 100; buf = buffers(c.trackId) }
        if (buf == null || !buf.readyToPlay()) { _state.value = "no-data"; log("track ${c.trackId} not available"); return }
        if (!awaitHostClock()) { _state.value = "no-clock"; return }
        if (port.loadedTrackId != c.trackId) port.prepare(buf, c.positionUs.coerceAtLeast(0))
        val nowHost = hostNow() ?: return
        val startLocal: Long; val position: Long
        if (c.startHostUs - nowHost > 3_000) { startLocal = localFor(c.startHostUs) ?: return; position = c.positionUs }
        else { val lead = 150_000L; startLocal = localFor(nowHost + lead) ?: return; position = timeline.positionAt(nowHost + lead) }   // late: join the timeline where it is now
        log("runPlay track=${c.trackId.take(8)} startHost-nowHost=${(c.startHostUs - nowHost) / 1000}ms position=$position startLocal-now=${(startLocal - localClock.nowMicros()) / 1000}ms")
        drift.reset(); port.setVolume(volume, muted)
        port.startAt(startLocal, position); started = true; _state.value = "playing"
    }

    private suspend fun runPause(c: Msg.PauseAt) {
        if (!awaitHostClock(1500)) { port.pause(c.positionUs); started = false; _state.value = "paused"; return }
        val at = localFor(c.atHostUs) ?: localClock.nowMicros()
        val wait = at - localClock.nowMicros()
        if (wait > 2_000) delay(wait / 1000)
        port.pause(c.positionUs); started = false; _state.value = "paused"
    }

    private fun tick() {
        if (!timeline.playing || !started) return
        val hn = hostNow() ?: return
        val audible = port.audiblePositionUs() ?: return
        val expected = timeline.positionAt(hn)
        val raw = audible - expected
        if (observeOnly()) { lastErrorUs = raw; log("obs expectedMs=${expected / 1000} audibleMs=${audible / 1000} errUs=$raw"); return }
        when (val a = drift.update(localClock.nowMicros(), audible, expected)) {
            is DriftAction.SetRate -> { log("drift setRate ${"%.4f".format(a.rate)} err=${audible - expected}us filtered=${drift.smoothedErrorUs}us"); port.setRate(a.rate); lastCorrectionUs = localClock.nowMicros() }
            is DriftAction.SeekTo -> { log("drift SEEK to ${a.positionUs} err=${audible - expected}us filtered=${drift.smoothedErrorUs}us"); port.seekTo(a.positionUs); port.setRate(1.0); lastCorrectionUs = localClock.nowMicros() }   // a seek also ends any slew in progress
            DriftAction.None -> {}
        }
        // Report the FILTERED error relative to the aligned baseline, never a raw reading: on real phones single readings swing +-100-200 ms
        // while the sound is steady to <1 ms, and showing raw values labelled a perfectly synchronised phone "Unsynchronized".
        lastErrorUs = if (drift.baselineUs != null) drift.smoothedErrorUs else null
    }

    /** Re-align right now (used after a live calibration change): seek to where the timeline says we should be and start measuring afresh. */
    fun resync() {
        if (!timeline.playing || !started) return
        val hn = hostNow() ?: return
        drift.reset(); port.setRate(1.0); port.seekTo(timeline.positionAt(hn) + 0)
    }

    val correcting: Boolean get() = drift.isCorrecting || localClock.nowMicros() - lastCorrectionUs < 3_000_000
    val rate: Double get() = drift.rate
    fun quality(clockUncertaintyUs: Long?): SyncQuality = SyncQualityRater.rate(clockUncertaintyUs != null, clockUncertaintyUs ?: 0, if (timeline.playing && started) lastErrorUs else null, correcting)
}
