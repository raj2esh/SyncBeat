package app.syncbeat.security

/** Pure-Kotlin SHA-256 / HMAC-SHA256 / PBKDF2 so behaviour is identical on Android, iOS and the JVM. Verified against published vectors. */
object Sha256 {
    private val K = intArrayOf(
        0x428a2f98, 0x71374491, -0x4a3f0431, -0x164a245b, 0x3956c25b, 0x59f111f1, -0x6dc07d5c, -0x54e3a12b, -0x27f85568, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, -0x7f214e02, -0x6423f959, -0x3e640e8c,
        -0x1b64963f, -0x1041b87a, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da, -0x67c1aeae, -0x57ce3993, -0x4ffcd838, -0x40a68039, -0x391ff40d, -0x2a586eb9, 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, -0x7e3d36d2, -0x6d8dd37b, -0x5d40175f, -0x57e599b5, -0x3db47490, -0x3893ae5d, -0x2e6d17e7, -0x2966f9dc, -0xbf1ca7b, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3, 0x748f82ee, 0x78a5636f, -0x7b3787ec, -0x7338fdf8, -0x6f410006, -0x5baf9315, -0x41065c09, -0x398e870e
    )
    private fun rotr(x: Int, n: Int) = (x ushr n) or (x shl (32 - n))

    /** Incremental hashing so multi-hundred-MB files never have to be held in memory. */
    class Stream {
        private val h = intArrayOf(0x6a09e667, -0x4498517b, 0x3c6ef372, -0x5ab00ac6, 0x510e527f, -0x64fa9774, 0x1f83d9ab, 0x5be0cd19)
        private val block = ByteArray(64); private var fill = 0; private var total = 0L; private val w = IntArray(64)
        fun update(data: ByteArray, off: Int = 0, len: Int = data.size - off) {
            var i = off; val end = off + len; total += len
            while (i < end) { val n = minOf(64 - fill, end - i); data.copyInto(block, fill, i, i + n); fill += n; i += n; if (fill == 64) { compress(); fill = 0 } }
        }
        fun digest(): ByteArray {
            val bitLen = total * 8
            update(byteArrayOf(0x80.toByte()), 0, 1); total -= 1
            while (fill != 56) { update(byteArrayOf(0), 0, 1); total -= 1 }
            val lenBytes = ByteArray(8) { (bitLen ushr (56 - 8 * it)).toByte() }; update(lenBytes, 0, 8)
            val out = ByteArray(32); for (i in 0 until 8) for (j in 0 until 4) out[i * 4 + j] = (h[i] ushr (24 - 8 * j)).toByte(); return out
        }
        private fun compress() {
            for (i in 0 until 16) w[i] = ((block[i * 4].toInt() and 0xFF) shl 24) or ((block[i * 4 + 1].toInt() and 0xFF) shl 16) or ((block[i * 4 + 2].toInt() and 0xFF) shl 8) or (block[i * 4 + 3].toInt() and 0xFF)
            for (i in 16 until 64) { val s0 = rotr(w[i - 15], 7) xor rotr(w[i - 15], 18) xor (w[i - 15] ushr 3); val s1 = rotr(w[i - 2], 17) xor rotr(w[i - 2], 19) xor (w[i - 2] ushr 10); w[i] = w[i - 16] + s0 + w[i - 7] + s1 }
            var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]; var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7]
            for (i in 0 until 64) {
                val t1 = hh + (rotr(e, 6) xor rotr(e, 11) xor rotr(e, 25)) + ((e and f) xor (e.inv() and g)) + K[i] + w[i]
                val t2 = (rotr(a, 2) xor rotr(a, 13) xor rotr(a, 22)) + ((a and b) xor (a and c) xor (b and c))
                hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2
            }
            h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh
        }
    }
    fun digest(data: ByteArray): ByteArray = Stream().also { it.update(data) }.digest()
}

object Hmac {
    fun sha256(key: ByteArray, msg: ByteArray): ByteArray {
        var k = if (key.size > 64) Sha256.digest(key) else key
        k = k.copyOf(64)
        val ipad = ByteArray(64) { (k[it].toInt() xor 0x36).toByte() }; val opad = ByteArray(64) { (k[it].toInt() xor 0x5c).toByte() }
        return Sha256.digest(opad + Sha256.digest(ipad + msg))
    }
}

object Pbkdf2 {
    fun hmacSha256(password: ByteArray, salt: ByteArray, iterations: Int, length: Int): ByteArray {
        val out = ByteArray(length); var block = 1; var pos = 0
        while (pos < length) {
            var u = Hmac.sha256(password, salt + byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
            val t = u.copyOf()
            for (i in 1 until iterations) { u = Hmac.sha256(password, u); for (j in t.indices) t[j] = (t[j].toInt() xor u[j].toInt()).toByte() }
            val n = minOf(32, length - pos); t.copyInto(out, pos, 0, n); pos += n; block++
        }
        return out
    }
}

/** Constant-time comparison. */
fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean { if (a.size != b.size) return false; var r = 0; for (i in a.indices) r = r or (a[i].toInt() xor b[i].toInt()); return r == 0 }
