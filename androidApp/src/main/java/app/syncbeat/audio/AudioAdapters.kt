@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.syncbeat.audio

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import app.syncbeat.room.TrackBuffer
import app.syncbeat.room.TrackStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/** Streamed-track cache on disk (bounded by the track size; deleted with the cache dir). */
class FileStorage(private val file: File, private val size: Long) : TrackStorage {
    private val raf = RandomAccessFile(file, "rw").also { it.setLength(size) }
    @Synchronized override fun write(offset: Long, data: ByteArray) { raf.seek(offset); raf.write(data) }
    @Synchronized override fun read(offset: Long, length: Int): ByteArray { val b = ByteArray(length); raf.seek(offset); raf.readFully(b); return b }
    @Synchronized override fun readAll(): ByteArray = read(0, size.toInt())
    override fun delete() { try { raf.close() } catch (_: Exception) {}; file.delete() }
}

/** Read-only storage straight over the host's own file (no copy is made for the host's player). */
class UriStorage(private val ctx: Context, private val uri: Uri, private val size: Long) : TrackStorage {
    private val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("cannot open $uri")
    private val ch = java.io.FileInputStream(pfd.fileDescriptor).channel
    @Synchronized override fun write(offset: Long, data: ByteArray) {}
    @Synchronized override fun read(offset: Long, length: Int): ByteArray { val bb = ByteBuffer.allocate(length); var p = offset; while (bb.hasRemaining()) { val n = ch.read(bb, p); if (n <= 0) break; p += n }; return bb.array().copyOf(bb.position()) }
    override fun readAll(): ByteArray = read(0, size.toInt())
    override fun delete() { try { pfd.close() } catch (_: Exception) {} }
}

/** ExoPlayer DataSource over a partially downloaded track: reads block (bounded) until the needed bytes have arrived. */
class TrackBufferDataSource(private val buffer: TrackBuffer) : BaseDataSource(true) {
    private var pos = 0L; private var uri: Uri? = null; private var opened = false
    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri; pos = dataSpec.position; transferInitializing(dataSpec); opened = true; transferStarted(dataSpec)
        return if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else buffer.info.sizeBytes - pos
    }
    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (pos >= buffer.info.sizeBytes) return C.RESULT_END_OF_INPUT
        var waited = 0
        var avail = buffer.ranges.contiguousFrom(pos)
        while (avail <= 0) {
            if (buffer.corrupt || waited > 20_000) throw IOException("track data not available at $pos")
            try { Thread.sleep(10) } catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw IOException("interrupted") }
            waited += 10; avail = buffer.ranges.contiguousFrom(pos)
        }
        val n = minOf(length.toLong(), avail, 64L * 1024).toInt()
        buffer.storage.read(pos, n).copyInto(target, offset); pos += n; bytesTransferred(n); return n
    }
    override fun getUri(): Uri? = uri
    override fun close() { if (opened) { opened = false; transferEnded() } }
    class Factory(private val b: TrackBuffer) : DataSource.Factory { override fun createDataSource(): DataSource = TrackBufferDataSource(b) }
}

/**
 * Taps the PCM that is actually being played and turns it into spectrum bands, so every visualisation shows real audio.
 * Costs nothing while [enabled] is false (UI sets it false when the app is in the background).
 */
class VisualizerSink : TeeAudioProcessor.AudioBufferSink {
    @Volatile var enabled = true
    private val _bands = MutableStateFlow(FloatArray(BANDS)); val bands: StateFlow<FloatArray> = _bands
    private val _level = MutableStateFlow(0f); val level: StateFlow<Float> = _level
    private var channels = 2; private var encoding = androidx.media3.common.C.ENCODING_PCM_16BIT; private var sr = 44100
    private val win = FloatArray(N); private var filled = 0
    private val hann = FloatArray(N) { (0.5 - 0.5 * cos(2 * PI * it / (N - 1))).toFloat() }
    private val smooth = FloatArray(BANDS)

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) { sr = sampleRateHz; channels = channelCount; this.encoding = encoding; filled = 0 }
    override fun handleBuffer(buffer: ByteBuffer) {
        if (!enabled || encoding != androidx.media3.common.C.ENCODING_PCM_16BIT) return
        val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        while (b.remaining() >= 2 * channels) {
            var m = 0f; for (c in 0 until channels) m += b.short / 32768f; win[filled++] = m / channels
            if (filled == N) { analyse(); filled = 0 }
        }
    }
    private fun analyse() {
        val re = FloatArray(N) { win[it] * hann[it] }; val im = FloatArray(N)
        fft(re, im)
        var rms = 0f; for (v in win) rms += v * v; _level.value = sqrt(rms / N).coerceIn(0f, 1f) * 3f
        val out = FloatArray(BANDS); val binHz = sr.toFloat() / N
        for (i in 0 until BANDS) {  // log-spaced bands, 40 Hz .. 12 kHz
            val lo = 40f * Math.pow(300.0, i / BANDS.toDouble()).toFloat(); val hi = 40f * Math.pow(300.0, (i + 1) / BANDS.toDouble()).toFloat()
            var s = 0f; var n = 0; var k = (lo / binHz).toInt().coerceAtLeast(1)
            while (k * binHz < hi && k < N / 2) { s += sqrt(re[k] * re[k] + im[k] * im[k]); n++; k++ }
            val mag = if (n > 0) s / n else 0f
            val norm = mag / (N / 4f)                    // a full-scale sine reads ~1.0 with a Hann window
            val db = 20f * log10(norm + 1e-6f)
            out[i] = ((db + 62f) / 62f).coerceIn(0f, 1f)
            smooth[i] = if (out[i] > smooth[i]) out[i] else smooth[i] * 0.88f + out[i] * 0.12f   // fast attack, slow release
            out[i] = smooth[i]
        }
        _bands.value = out
    }
    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size; var j = 0
        for (i in 1 until n) { var bit = n shr 1; while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }; j = j xor bit; if (i < j) { val t = re[i]; re[i] = re[j]; re[j] = t } }
        var len = 2
        while (len <= n) { val ang = -2 * PI / len; val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
            var i = 0; while (i < n) { var cr = 1f; var ci = 0f
                for (k in 0 until len / 2) { val ur = re[i + k]; val ui = im[i + k]; val vr = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci; val vi = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k] = ur + vr; im[i + k] = ui + vi; re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi; val ncr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = ncr }
                i += len }
            len = len shl 1 }
    }
    fun clear() { _bands.value = FloatArray(BANDS); _level.value = 0f; smooth.fill(0f) }
    companion object { const val N = 1024; const val BANDS = 32 }
}
