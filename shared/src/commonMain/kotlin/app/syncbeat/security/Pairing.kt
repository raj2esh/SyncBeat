package app.syncbeat.security

import app.syncbeat.core.*
import app.syncbeat.protocol.FrameCipher

/** What a host shows (and a QR carries): room id + 8-char base32 secret (40 bits) + a non-authoritative address hint. */
data class JoinInfo(val roomId: String, val code: String, val hostHint: String? = null, val port: Int = 0) {
    fun toUri(): String = "syncbeat://join/$roomId/$code" + (hostHint?.let { "?h=$it&p=$port" } ?: "")
    val displayCode: String get() = code.chunked(4).joinToString("-")
    companion object {
        fun parse(s: String): JoinInfo? {
            val t = s.trim()
            if (t.startsWith("syncbeat://join/")) {
                val rest = t.removePrefix("syncbeat://join/"); val path = rest.substringBefore('?'); val q = rest.substringAfter('?', "")
                val parts = path.split('/'); if (parts.size != 2) return null
                val code = normalizeCode(parts[1]) ?: return null
                val kv = q.split('&').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
                return JoinInfo(parts[0], code, kv["h"], kv["p"]?.toIntOrNull() ?: 0)
            }
            return null
        }
        /** Accepts lower case, hyphens/spaces, and the digit 0 for the letter O (base32 has no 0 or 1, so the mapping is unambiguous). */
        fun normalizeCode(s: String): String? { val c = s.uppercase().filter { it != '-' && it != ' ' }.replace('0', 'O'); return if (c.length == 8 && Base32.isValid(c)) c else null }
        fun newCode(): String = Base32.encode(secureRandomBytes(5)).take(8)
        fun newRoomId(): String = Hex.encode(secureRandomBytes(8))
    }
}

/** Handshake: mutual proof of the pairing secret, then per-direction session keys. The secret itself never crosses the wire. */
object Handshake {
    private const val ITER = 4000
    fun pairingKey(roomId: String, code: String): ByteArray = Pbkdf2.hmacSha256(code.encodeToByteArray(), "syncbeat/v1/$roomId".encodeToByteArray(), ITER, 32)
    private fun mac(k: ByteArray, label: String, vararg parts: ByteArray): ByteArray { val w = ByteWriter(); w.bytes(label.encodeToByteArray()); for (p in parts) { w.u16(p.size); w.bytes(p) }; return Hmac.sha256(k, w.toByteArray()) }
    fun newNonce() = secureRandomBytes(16)
    fun hostProof(k: ByteArray, roomId: String, nonceH: ByteArray, nonceG: ByteArray) = mac(k, "H", roomId.encodeToByteArray(), nonceH, nonceG)
    fun guestProof(k: ByteArray, deviceId: String, nonceG: ByteArray, nonceH: ByteArray) = mac(k, "G", deviceId.encodeToByteArray(), nonceG, nonceH)
    /** Returns (host cipher, guest cipher) - each side only uses its own. Direction ids keep nonces from colliding. */
    fun hostCipher(k: ByteArray, nonceG: ByteArray, nonceH: ByteArray): FrameCipher { val (g2h, h2g) = keys(k, nonceG, nonceH); return FrameCipher(h2g, g2h, 2, 1) }
    fun guestCipher(k: ByteArray, nonceG: ByteArray, nonceH: ByteArray): FrameCipher { val (g2h, h2g) = keys(k, nonceG, nonceH); return FrameCipher(g2h, h2g, 1, 2) }
    private fun keys(k: ByteArray, nonceG: ByteArray, nonceH: ByteArray): Pair<ByteArray, ByteArray> {
        val sk = mac(k, "session", nonceG, nonceH); return mac(sk, "g2h") to mac(sk, "h2g")
    }
}

/** Brute-force / flood protection for the join handshake on the host. */
class JoinRateLimiter(private val maxFailures: Int = 5, private val windowUs: Long = 60_000_000, private val lockUs: Long = 120_000_000) {
    private val failures = HashMap<String, ArrayList<Long>>(); private val locked = HashMap<String, Long>()
    fun allowed(peer: String, nowUs: Long): Boolean = (locked[peer] ?: Long.MIN_VALUE) <= nowUs
    fun failed(peer: String, nowUs: Long) {
        val l = failures.getOrPut(peer) { ArrayList() }; l.add(nowUs); l.removeAll { nowUs - it > windowUs }
        if (l.size >= maxFailures) { locked[peer] = nowUs + lockUs; l.clear() }
    }
    fun succeeded(peer: String) { failures.remove(peer) }
}
