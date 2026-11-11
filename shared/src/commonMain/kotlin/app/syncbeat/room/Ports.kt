package app.syncbeat.room

import app.syncbeat.audio.RangeSet
import app.syncbeat.protocol.TrackInfo

/** Host-side access to a track's bytes (local file, cached copy...). The host never uploads anywhere except to authenticated room members. */
interface TrackSource { val info: TrackInfo; suspend fun read(offset: Long, length: Int): ByteArray }

/** Guest-side byte storage for a streamed track (memory or a cache file). */
interface TrackStorage { fun write(offset: Long, data: ByteArray); fun read(offset: Long, length: Int): ByteArray; fun readAll(): ByteArray; fun delete() }

class MemoryStorage(size: Int) : TrackStorage {
    private val buf = ByteArray(size)
    override fun write(offset: Long, data: ByteArray) { data.copyInto(buf, offset.toInt()) }
    override fun read(offset: Long, length: Int) = buf.copyOfRange(offset.toInt(), (offset + length).toInt())
    override fun readAll() = buf.copyOf()
    override fun delete() {}
}

/** A track being received: storage + which byte ranges are present. Players read only ranges that are present. */
class TrackBuffer(val info: TrackInfo, val storage: TrackStorage) {
    val ranges = RangeSet(info.sizeBytes)
    @kotlin.concurrent.Volatile var verified = false
    @kotlin.concurrent.Volatile var corrupt = false
    val fraction: Float get() = if (info.sizeBytes <= 0) 0f else (ranges.received.toDouble() / info.sizeBytes).toFloat()
    /** Enough of the start of the file to begin decoding safely (min of 512 KiB / 25% / whole file). */
    fun readyToPlay(): Boolean = !corrupt && ranges.contiguousFrom(0) >= minOf(info.sizeBytes, maxOf(256L * 1024, minOf(512L * 1024, info.sizeBytes / 4)))
}

/** Platform audio output. Implemented with ExoPlayer on Android and AVFoundation on iOS. All positions are microseconds of *track* time. */
interface PlayerPort {
    /** Load the track so playback can begin quickly at [startPositionUs]. Suspends until decoder + buffers are ready. */
    suspend fun prepare(buffer: TrackBuffer, startPositionUs: Long)
    /** Make [positionUs] of the loaded track audible at local monotonic time [startLocalUs] (immediately if already past). */
    fun startAt(startLocalUs: Long, positionUs: Long)
    fun pause(positionUs: Long)
    fun stop()
    fun setRate(rate: Double)
    fun seekTo(positionUs: Long)
    fun setVolume(volume: Float, muted: Boolean)
    /** Track position that is audible right now (output latency already subtracted), or null if not playing. */
    fun audiblePositionUs(): Long?
    fun bufferedMs(): Long
    /** Which track the port currently has loaded. */
    val loadedTrackId: String?
}

/** Guest-side output for live audio mode: a small PCM16 queue in front of the sound device. */
interface LivePort {
    fun open(sampleRate: Int, channels: Int)
    /** Queue interleaved PCM16LE samples; may block briefly when the device queue is full. */
    fun write(pcm: ByteArray)
    /** Audio already queued but not yet heard, in microseconds. */
    fun bufferedUs(): Long
    /** Delay between the device queue and the speaker, in microseconds. */
    fun outputLatencyUs(): Long
    fun setVolume(volume: Float, muted: Boolean)
    fun close()
}
