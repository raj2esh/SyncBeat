package app.syncbeat

import app.syncbeat.core.*
import app.syncbeat.protocol.*
import app.syncbeat.room.*
import app.syncbeat.security.Sha256
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.random.Random

/** A device clock derived from the real monotonic clock with an arbitrary offset and crystal error. */
class SimMicroClock(private val offsetUs: Long, private val ppm: Double) : MicroClock {
    override fun nowMicros(): Long = offsetUs + (monotonicMicros() * (1 + ppm * 1e-6)).toLong()
}

/**
 * Simulated audio output. Position advances with the device's own (drifting) clock. [unmodeledLatencyUs] is sound-delay the software does
 * NOT know about: it is invisible to every software measurement and only shows in [heardPositionUs], exactly like real hardware.
 */
class SimPort(private val clock: MicroClock, private val audioPpm: Double = 0.0, private val unmodeledLatencyUs: Long = 0, private val prepareMs: Long = 60) : PlayerPort {
    @Volatile private var anchorLocal = 0L; @Volatile private var anchorPos = 0L; @Volatile private var rate = 1.0; @Volatile private var playing = false
    @Volatile private var loaded: String? = null
    override val loadedTrackId get() = loaded
    var seeks = 0; var rateChanges = 0; val rates = ArrayList<Double>()
    override suspend fun prepare(buffer: TrackBuffer, startPositionUs: Long) { delay(prepareMs + Random.nextLong(0, 40)); loaded = buffer.info.id }
    override fun startAt(startLocalUs: Long, positionUs: Long) { anchorLocal = startLocalUs; anchorPos = positionUs; rate = 1.0; playing = true }
    override fun pause(positionUs: Long) { playing = false; anchorPos = positionUs }
    override fun stop() { playing = false; anchorPos = 0 }
    override fun setRate(rate: Double) { val p = audiblePositionUs(); if (p != null) { anchorPos = p; anchorLocal = clock.nowMicros() }; this.rate = rate; rateChanges++; rates.add(rate) }
    override fun seekTo(positionUs: Long) { anchorPos = positionUs; anchorLocal = clock.nowMicros(); seeks++ }
    override fun setVolume(volume: Float, muted: Boolean) {}
    override fun audiblePositionUs(): Long? { if (!playing) return null; val now = clock.nowMicros(); if (now < anchorLocal) return null; return anchorPos + ((now - anchorLocal) * rate * (1 + audioPpm * 1e-6)).toLong() }
    override fun bufferedMs() = 5000L
    /** What a microphone next to the speaker would hear *right now* (position the sound being emitted corresponds to). */
    fun heardPositionUs(): Long? = audiblePositionUs()?.let { it - unmodeledLatencyUs }
    val heldPositionUs get() = anchorPos
    val isPlaying get() = playing
}

class FakeTrack(override val info: TrackInfo, val bytes: ByteArray) : TrackSource {
    override suspend fun read(offset: Long, length: Int) = bytes.copyOfRange(offset.toInt(), (offset + length).toInt())
    companion object {
        fun make(id: String, seconds: Int, kb: Int = 300, corruptHash: Boolean = false): FakeTrack {
            val b = ByteArray(kb * 1024).also { Random(id.hashCode()).nextBytes(it) }
            val h = Sha256.digest(b).let { Hex.encode(it) }
            return FakeTrack(TrackInfo(id, "Track $id", "Test", "", seconds * 1000L, b.size.toLong(), if (corruptHash) "00".repeat(32) else h, "audio/test"), b)
        }
    }
}
