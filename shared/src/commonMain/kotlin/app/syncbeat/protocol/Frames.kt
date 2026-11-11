package app.syncbeat.protocol

import app.syncbeat.core.ByteReader
import app.syncbeat.core.ByteWriter
import app.syncbeat.security.ChaCha20Poly1305

object Crc32 {
    private val T = IntArray(256) { n -> var c = n; repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0xEDB88320.toInt() else c ushr 1 }; c }
    fun of(b: ByteArray, off: Int = 0, len: Int = b.size - off): Long { var c = -1; for (i in off until off + len) c = T[(c xor b[i].toInt()) and 0xFF] xor (c ushr 8); return (c.inv().toLong()) and 0xFFFFFFFFL }
}

/** Wire frame kinds. */
object Kind { const val CONTROL = 0; const val AUDIO = 1; const val LIVE = 2 }
const val MAX_FRAME = 1 shl 20          // 1 MiB hard cap: protects against hostile length prefixes / unbounded memory
const val AUDIO_CHUNK = 32 * 1024

/** Audio chunk body: trackHash(8) offset(8) crc32(4) data. */
class AudioChunk(val trackHash: Long, val offset: Long, val data: ByteArray) {
    fun encode(): ByteArray { val w = ByteWriter(data.size + 20); w.i64(trackHash); w.i64(offset); w.u32(Crc32.of(data)); w.bytes(data); return w.toByteArray() }
    companion object {
        /** Returns null if the chunk is malformed or its CRC does not match. */
        fun decode(b: ByteArray): AudioChunk? = try {
            val r = ByteReader(b); val th = r.i64(); val off = r.i64(); val crc = r.u32(); val d = r.rest()
            if (off < 0 || Crc32.of(d) != crc) null else AudioChunk(th, off, d)
        } catch (e: IllegalArgumentException) { null }
        fun hashOf(trackId: String): Long { var h = 1125899906842597L; for (c in trackId) h = 31 * h + c.code; return h }
    }
}

/**
 * Frame layout on the wire:  [u32 length][body...]   where body = [u8 kind][payload] (plaintext, handshake only)
 * or, after authentication,  [u32 length][u64 counter][AEAD(kind||payload)] with the counter as nonce and AAD.
 * Counters are strictly increasing per direction; anything else is a replay and is dropped.
 */
class FrameCipher(private val sendKey: ByteArray, private val recvKey: ByteArray, private val dirSend: Int, private val dirRecv: Int) {
    private var sendCounter = 0L; private var lastRecv = -1L
    private fun nonce(dir: Int, c: Long): ByteArray { val w = ByteWriter(12); w.u32(dir.toLong()); w.i64(c); return w.toByteArray() }
    private fun aad(c: Long) = ByteWriter(8).also { it.i64(c) }.toByteArray()

    fun seal(kind: Int, payload: ByteArray): ByteArray {
        val c = sendCounter++
        val plain = ByteArray(payload.size + 1); plain[0] = kind.toByte(); payload.copyInto(plain, 1)
        val w = ByteWriter(plain.size + 24); w.i64(c); w.bytes(ChaCha20Poly1305.seal(sendKey, nonce(dirSend, c), aad(c), plain)); return w.toByteArray()
    }
    /** Returns (kind, payload) or null on authentication failure / replay / malformed input. */
    fun open(body: ByteArray): Pair<Int, ByteArray>? {
        if (body.size < 8 + 16 + 1) return null
        val r = ByteReader(body); val c = r.i64()
        if (c <= lastRecv) return null
        val plain = ChaCha20Poly1305.open(recvKey, nonce(dirRecv, c), aad(c), r.rest()) ?: return null
        lastRecv = c
        return plain[0].toInt() and 0xFF to plain.copyOfRange(1, plain.size)
    }
}
