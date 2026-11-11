package app.syncbeat.security

/** RFC 8439 AEAD in pure Kotlin. Used for every post-handshake frame (confidentiality + integrity). */
object ChaCha20Poly1305 {
    private fun rotl(x: Int, n: Int) = (x shl n) or (x ushr (32 - n))
    private fun le32(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun block(key: ByteArray, counter: Int, nonce: ByteArray, out: ByteArray) {
        val s = IntArray(16); s[0] = 0x61707865; s[1] = 0x3320646e; s[2] = 0x79622d32; s[3] = 0x6b206574
        for (i in 0 until 8) s[4 + i] = le32(key, i * 4); s[12] = counter; for (i in 0 until 3) s[13 + i] = le32(nonce, i * 4)
        val x = s.copyOf()
        fun qr(a: Int, b: Int, c: Int, d: Int) {
            x[a] += x[b]; x[d] = rotl(x[d] xor x[a], 16); x[c] += x[d]; x[b] = rotl(x[b] xor x[c], 12)
            x[a] += x[b]; x[d] = rotl(x[d] xor x[a], 8); x[c] += x[d]; x[b] = rotl(x[b] xor x[c], 7)
        }
        repeat(10) { qr(0, 4, 8, 12); qr(1, 5, 9, 13); qr(2, 6, 10, 14); qr(3, 7, 11, 15); qr(0, 5, 10, 15); qr(1, 6, 11, 12); qr(2, 7, 8, 13); qr(3, 4, 9, 14) }
        for (i in 0 until 16) { val v = x[i] + s[i]; out[i * 4] = v.toByte(); out[i * 4 + 1] = (v ushr 8).toByte(); out[i * 4 + 2] = (v ushr 16).toByte(); out[i * 4 + 3] = (v ushr 24).toByte() }
    }

    private fun xor(key: ByteArray, nonce: ByteArray, startCounter: Int, input: ByteArray): ByteArray {
        val out = ByteArray(input.size); val ks = ByteArray(64); var ctr = startCounter; var i = 0
        while (i < input.size) { block(key, ctr++, nonce, ks); val n = minOf(64, input.size - i); for (j in 0 until n) out[i + j] = (input[i + j].toInt() xor ks[j].toInt()).toByte(); i += n }
        return out
    }

    private fun u32(b: ByteArray, o: Int): Long = le32(b, o).toLong() and 0xFFFFFFFFL

    private fun poly1305(key: ByteArray, msg: ByteArray): ByteArray {
        // 130-bit arithmetic in 5 x 26-bit limbs (poly1305-donna style).
        val r0 = (u32(key, 0)) and 0x3ffffffL; val r1 = (u32(key, 3) ushr 2) and 0x3ffff03L; val r2 = (u32(key, 6) ushr 4) and 0x3ffc0ffL
        val r3 = (u32(key, 9) ushr 6) and 0x3f03fffL; val r4 = (u32(key, 12) ushr 8) and 0x00fffffL
        val s1 = r1 * 5; val s2 = r2 * 5; val s3 = r3 * 5; val s4 = r4 * 5
        var h0 = 0L; var h1 = 0L; var h2 = 0L; var h3 = 0L; var h4 = 0L
        var off = 0
        val blk = ByteArray(16)
        while (off < msg.size) {
            val n = minOf(16, msg.size - off)
            blk.fill(0); msg.copyInto(blk, 0, off, off + n)
            var hibit = 1L shl 24
            if (n < 16) { blk[n] = 1; hibit = 0 }
            h0 += u32(blk, 0) and 0x3ffffffL
            h1 += (u32(blk, 3) ushr 2) and 0x3ffffffL
            h2 += (u32(blk, 6) ushr 4) and 0x3ffffffL
            h3 += (u32(blk, 9) ushr 6) and 0x3ffffffL
            h4 += (u32(blk, 12) ushr 8) or hibit
            val d0 = h0 * r0 + h1 * s4 + h2 * s3 + h3 * s2 + h4 * s1
            var d1 = h0 * r1 + h1 * r0 + h2 * s4 + h3 * s3 + h4 * s2
            var d2 = h0 * r2 + h1 * r1 + h2 * r0 + h3 * s4 + h4 * s3
            var d3 = h0 * r3 + h1 * r2 + h2 * r1 + h3 * r0 + h4 * s4
            var d4 = h0 * r4 + h1 * r3 + h2 * r2 + h3 * r1 + h4 * r0
            var c = d0 ushr 26; h0 = d0 and 0x3ffffffL; d1 += c; c = d1 ushr 26; h1 = d1 and 0x3ffffffL; d2 += c; c = d2 ushr 26; h2 = d2 and 0x3ffffffL
            d3 += c; c = d3 ushr 26; h3 = d3 and 0x3ffffffL; d4 += c; c = d4 ushr 26; h4 = d4 and 0x3ffffffL; h0 += c * 5; c = h0 ushr 26; h0 = h0 and 0x3ffffffL; h1 += c
            off += 16
        }
        var c = h1 ushr 26; h1 = h1 and 0x3ffffffL; h2 += c; c = h2 ushr 26; h2 = h2 and 0x3ffffffL; h3 += c; c = h3 ushr 26; h3 = h3 and 0x3ffffffL
        h4 += c; c = h4 ushr 26; h4 = h4 and 0x3ffffffL; h0 += c * 5; c = h0 ushr 26; h0 = h0 and 0x3ffffffL; h1 += c
        var g0 = h0 + 5; c = g0 ushr 26; g0 = g0 and 0x3ffffffL
        var g1 = h1 + c; c = g1 ushr 26; g1 = g1 and 0x3ffffffL
        var g2 = h2 + c; c = g2 ushr 26; g2 = g2 and 0x3ffffffL
        var g3 = h3 + c; c = g3 ushr 26; g3 = g3 and 0x3ffffffL
        val g4 = h4 + c - (1L shl 26)
        val mask = (g4 ushr 63) - 1 // all ones when h >= p
        val nm = mask.inv()
        h0 = (h0 and nm) or (g0 and mask); h1 = (h1 and nm) or (g1 and mask); h2 = (h2 and nm) or (g2 and mask); h3 = (h3 and nm) or (g3 and mask); h4 = (h4 and nm) or ((g4 and 0x3ffffffL) and mask)
        val w0 = (h0 or (h1 shl 26)) and 0xFFFFFFFFL
        val w1 = ((h1 ushr 6) or (h2 shl 20)) and 0xFFFFFFFFL
        val w2 = ((h2 ushr 12) or (h3 shl 14)) and 0xFFFFFFFFL
        val w3 = ((h3 ushr 18) or (h4 shl 8)) and 0xFFFFFFFFL
        val t0 = w0 + u32(key, 16); val t1 = w1 + u32(key, 20) + (t0 ushr 32); val t2 = w2 + u32(key, 24) + (t1 ushr 32); val t3 = w3 + u32(key, 28) + (t2 ushr 32)
        val out = ByteArray(16); val ws = longArrayOf(t0, t1, t2, t3)
        for (i in 0 until 4) for (j in 0 until 4) out[i * 4 + j] = (ws[i] ushr (8 * j)).toByte()
        return out
    }

    private fun pad16(n: Int) = (16 - n % 16) % 16
    private fun macData(aad: ByteArray, ct: ByteArray): ByteArray {
        val out = ByteArray(aad.size + pad16(aad.size) + ct.size + pad16(ct.size) + 16)
        aad.copyInto(out); ct.copyInto(out, aad.size + pad16(aad.size))
        val p = aad.size + pad16(aad.size) + ct.size + pad16(ct.size)
        for (i in 0 until 8) { out[p + i] = (aad.size.toLong() ushr (8 * i)).toByte(); out[p + 8 + i] = (ct.size.toLong() ushr (8 * i)).toByte() }
        return out
    }

    /** Returns ciphertext || 16-byte tag. [nonce] is 12 bytes. */
    fun seal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray {
        require(key.size == 32 && nonce.size == 12)
        val otk = ByteArray(64).also { block(key, 0, nonce, it) }.copyOf(32)
        val ct = xor(key, nonce, 1, plain)
        return ct + poly1305(otk, macData(aad, ct))
    }
    /** Returns plaintext or null if authentication fails. */
    fun open(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? {
        require(key.size == 32 && nonce.size == 12)
        if (sealed.size < 16) return null
        val ct = sealed.copyOfRange(0, sealed.size - 16); val tag = sealed.copyOfRange(sealed.size - 16, sealed.size)
        val otk = ByteArray(64).also { block(key, 0, nonce, it) }.copyOf(32)
        if (!constantTimeEquals(tag, poly1305(otk, macData(aad, ct)))) return null
        return xor(key, nonce, 1, ct)
    }
}
