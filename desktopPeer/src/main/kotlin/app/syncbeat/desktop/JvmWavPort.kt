package app.syncbeat.desktop

import app.syncbeat.core.MicroClock
import app.syncbeat.room.PlayerPort
import app.syncbeat.room.TrackBuffer
import kotlinx.coroutines.delay
import javax.sound.sampled.*
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * PCM WAV player on javax.sound for the desktop peer. Honest scope: 16-bit PCM WAV only. It exists so a laptop can be a real second
 * device on the LAN for exercising the sync engine; Android uses ExoPlayer for real music formats.
 * [channel]: -1 = both channels as recorded, 0/1 = play ONLY that source channel (duplicated to both speakers). The acoustic test uses this
 * so two devices emit different, separable tones.
 * [outputLatencyUs] = how long after a sample is handed to the audio API it is audible (platform estimate + calibration).
 */
class JvmWavPort(private val clock: MicroClock, private val channel: Int = -1, var outputLatencyUs: Long = 40_000, private val bufferFrames: Int = 2048) : PlayerPort {
    private var pcm = ByteArray(0); private var sr = 44100; private var ch = 2
    private var loaded: String? = null; override val loadedTrackId get() = loaded
    private class Snap(val written: Long, val srcAfter: Double, val atNanos: Long)
    @Volatile private var worker: Thread? = null
    @Volatile private var rate = 1.0; @Volatile private var playing = false; @Volatile private var run = 0
    @Volatile private var line: SourceDataLine? = null; @Volatile private var snap: Snap? = null
    @Volatile private var volume = 1f; @Volatile private var muted = false; @Volatile private var pendingSeek = -1.0
    var seeks = 0; var rateChanges = 0

    override suspend fun prepare(buffer: TrackBuffer, startPositionUs: Long) {
        var waited = 0; while (!buffer.ranges.complete && waited < 30_000) { delay(50); waited += 50 }
        parseWav(buffer.storage.readAll()); loaded = buffer.info.id
    }
    private fun parseWav(b: ByteArray) {
        fun u32(o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)
        fun u16(o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
        require(String(b, 0, 4) == "RIFF" && String(b, 8, 4) == "WAVE") { "not a WAV file" }
        var p = 12; var found = false
        while (p + 8 <= b.size) {
            val id = String(b, p, 4); val len = u32(p + 4)
            if (id == "fmt ") { require(u16(p + 8) == 1 && u16(p + 22) == 16) { "only 16-bit PCM WAV supported" }; ch = u16(p + 10); sr = u32(p + 12) }
            if (id == "data") { pcm = b.copyOfRange(p + 8, minOf(b.size, p + 8 + len)); found = true; break }
            p += 8 + len + (len and 1)
        }
        require(found) { "no data chunk" }
    }
    private fun frames() = pcm.size / (2 * ch)
    private fun sample(frame: Int, c: Int): Int { val o = (frame * ch + c) * 2; return ((pcm[o + 1].toInt() shl 8) or (pcm[o].toInt() and 0xFF)).toShort().toInt() }

    override fun startAt(startLocalUs: Long, positionUs: Long) {
        stop(); val my = ++run; playing = true
        worker = thread(name = "wav-out", isDaemon = true, priority = Thread.MAX_PRIORITY) {
            val fmt = AudioFormat(sr.toFloat(), 16, 2, true, false)
            val l = AudioSystem.getSourceDataLine(fmt); l.open(fmt, bufferFrames * 4); line = l
            // First sample must be AUDIBLE at startLocalUs, i.e. handed to the API outputLatencyUs earlier.
            val writeAt = startLocalUs - outputLatencyUs
            val wait = writeAt - clock.nowMicros(); if (wait > 3000) Thread.sleep((wait - 2000) / 1000)
            while (clock.nowMicros() < writeAt && run == my) Thread.onSpinWait()
            var src = positionUs * sr / 1_000_000.0
            val late = clock.nowMicros() - writeAt; if (late > 0) src += late * sr / 1_000_000.0   // late: join the timeline where it is now
            var written = 0L; val out = ByteArray(512 * 4); l.start()
            while (run == my && src < frames() - 2) {
                if (pendingSeek >= 0) { src = pendingSeek; pendingSeek = -1.0 }
                val r = rate; val srcCh = if (channel in 0..1 && ch >= 2) channel else -1; var n = 0
                while (n < 512 && src < frames() - 2) {
                    val i = src.toInt(); val f = src - i
                    for (c in 0 until 2) {
                        val sc = if (srcCh >= 0) srcCh else if (ch == 1) 0 else c
                        val v = (sample(i, sc) * (1 - f) + sample(i + 1, sc) * f) * (if (muted) 0f else volume)
                        val iv = v.roundToInt().coerceIn(-32768, 32767); out[n * 4 + c * 2] = iv.toByte(); out[n * 4 + c * 2 + 1] = (iv shr 8).toByte()
                    }
                    src += r; n++
                }
                l.write(out, 0, n * 4); written += n; snap = Snap(written, src, System.nanoTime())
            }
            if (run == my) { l.drain(); playing = false }
            l.stop(); l.close()
        }
    }
    override fun pause(positionUs: Long) { stop() }
    override fun stop() { run++; playing = false; worker?.join(500); worker = null; line = null; snap = null }
    override fun setRate(rate: Double) { this.rate = rate; rateChanges++ }
    override fun seekTo(positionUs: Long) { pendingSeek = positionUs * sr / 1_000_000.0; seeks++ }
    override fun setVolume(volume: Float, muted: Boolean) { this.volume = volume; this.muted = muted }
    /** Position of the sample leaving the speaker now = source position at last write minus what is still queued, minus API->air latency. */
    override fun audiblePositionUs(): Long? {
        val l = line ?: return null; val s = snap ?: return null; if (!playing) return null
        val played = l.longFramePosition
        val queued = (s.written - played).coerceAtLeast(0)
        val srcNow = s.srcAfter - queued * rate
        return (srcNow * 1_000_000.0 / sr - outputLatencyUs * rate).toLong()
    }
    override fun bufferedMs() = 2000L
}
