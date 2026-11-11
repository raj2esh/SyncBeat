package app.syncbeat.desktop

import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/** Stereo test track for acoustic measurement: L = 1.6 kHz bursts, R = 2.6 kHz bursts, both every [periodMs], aligned. Each device plays one channel only. */
object TestSignal {
    fun write(f: File, seconds: Int = 40, periodMs: Int = 500, burstMs: Int = 12, sr: Int = 44100) {
        val frames = sr * seconds; val data = ByteArray(frames * 4)
        val burst = sr * burstMs / 1000; val period = sr * periodMs / 1000
        for (i in 0 until frames) {
            val k = i % period; var l = 0; var r = 0
            if (k < burst) { val env = sin(PI * k / burst).let { it * it }; l = (sin(2 * PI * 1600 * k / sr) * env * 30000).toInt(); r = (sin(2 * PI * 2600 * k / sr) * env * 30000).toInt() }
            data[i * 4] = l.toByte(); data[i * 4 + 1] = (l shr 8).toByte(); data[i * 4 + 2] = r.toByte(); data[i * 4 + 3] = (r shr 8).toByte()
        }
        fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
        fun le16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
        f.outputStream().use { o ->
            o.write("RIFF".toByteArray()); o.write(le32(36 + data.size)); o.write("WAVE".toByteArray()); o.write("fmt ".toByteArray()); o.write(le32(16)); o.write(le16(1)); o.write(le16(2))
            o.write(le32(sr)); o.write(le32(sr * 4)); o.write(le16(4)); o.write(le16(16)); o.write("data".toByteArray()); o.write(le32(data.size)); o.write(data)
        }
    }
}
