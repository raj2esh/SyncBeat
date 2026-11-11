package app.syncbeat.core

class ByteWriter(initial: Int = 64) {
    private var buf = ByteArray(initial); var size = 0; private set
    private fun ensure(n: Int) { if (size + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + n)) }
    fun u8(v: Int) { ensure(1); buf[size++] = v.toByte() }
    fun u16(v: Int) { u8(v ushr 8); u8(v) }
    fun u32(v: Long) { u8((v ushr 24).toInt()); u8((v ushr 16).toInt()); u8((v ushr 8).toInt()); u8(v.toInt()) }
    fun i64(v: Long) { for (s in 56 downTo 0 step 8) u8((v ushr s).toInt()) }
    fun bytes(b: ByteArray, off: Int = 0, len: Int = b.size - off) { ensure(len); b.copyInto(buf, size, off, off + len); size += len }
    fun toByteArray() = buf.copyOf(size)
}

class ByteReader(private val b: ByteArray, var pos: Int = 0, private val end: Int = b.size) {
    val remaining get() = end - pos
    private fun need(n: Int) { if (n < 0 || pos + n > end) throw IllegalArgumentException("truncated: need $n have ${end - pos}") }
    fun u8(): Int { need(1); return b[pos++].toInt() and 0xFF }
    fun u16(): Int = (u8() shl 8) or u8()
    fun u32(): Long = (u8().toLong() shl 24) or (u8().toLong() shl 16) or (u8().toLong() shl 8) or u8().toLong()
    fun i64(): Long { var v = 0L; repeat(8) { v = (v shl 8) or u8().toLong() }; return v }
    fun bytes(n: Int): ByteArray { need(n); val r = b.copyOfRange(pos, pos + n); pos += n; return r }
    fun rest(): ByteArray = bytes(remaining)
}

object Hex {
    private const val D = "0123456789abcdef"
    fun encode(b: ByteArray): String { val s = StringBuilder(b.size * 2); for (x in b) { s.append(D[(x.toInt() shr 4) and 15]); s.append(D[x.toInt() and 15]) }; return s.toString() }
    fun decode(s: String): ByteArray { require(s.length % 2 == 0); return ByteArray(s.length / 2) { ((D.indexOf(s[it * 2]) shl 4) or D.indexOf(s[it * 2 + 1])).toByte() } }
}

/** RFC 4648 base32 (no padding), used for the human-typable join code. */
object Base32 {
    private const val A = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    fun encode(b: ByteArray): String {
        val sb = StringBuilder(); var buffer = 0; var bits = 0
        for (x in b) { buffer = (buffer shl 8) or (x.toInt() and 0xFF); bits += 8; while (bits >= 5) { sb.append(A[(buffer shr (bits - 5)) and 31]); bits -= 5 } ; buffer = buffer and ((1 shl bits) - 1) }
        if (bits > 0) sb.append(A[(buffer shl (5 - bits)) and 31])
        return sb.toString()
    }
    fun isValid(s: String) = s.isNotEmpty() && s.all { it in A }
}
