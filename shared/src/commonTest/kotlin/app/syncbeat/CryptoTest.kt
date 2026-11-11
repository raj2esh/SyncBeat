package app.syncbeat

import app.syncbeat.core.*
import app.syncbeat.security.*
import kotlin.test.*

class CryptoTest {
    private fun h(s: String) = Hex.decode(s.replace(" ", "").replace("\n", ""))
    @Test fun sha256Vectors() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Hex.encode(Sha256.digest("abc".encodeToByteArray())))
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Hex.encode(Sha256.digest(ByteArray(0))))
        assertEquals("248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1", Hex.encode(Sha256.digest("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray())))
        assertEquals("cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0", Hex.encode(Sha256.digest(ByteArray(1_000_000) { 'a'.code.toByte() })))
    }
    @Test fun hmacRfc4231() {
        assertEquals("b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7", Hex.encode(Hmac.sha256(ByteArray(20) { 0x0b }, "Hi There".encodeToByteArray())))
        assertEquals("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843", Hex.encode(Hmac.sha256("Jefe".encodeToByteArray(), "what do ya want for nothing?".encodeToByteArray())))
        // key longer than the block size (RFC 4231 case 6)
        assertEquals("60e431591ee0b67f0d8a26aacbf5b77f8e0bc6213728c5140546040f0ee37f54", Hex.encode(Hmac.sha256(ByteArray(131) { 0xaa.toByte() }, "Test Using Larger Than Block-Size Key - Hash Key First".encodeToByteArray())))
    }
    @Test fun pbkdf2Vectors() {
        assertEquals("120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b", Hex.encode(Pbkdf2.hmacSha256("password".encodeToByteArray(), "salt".encodeToByteArray(), 1, 32)))
        assertEquals("ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43", Hex.encode(Pbkdf2.hmacSha256("password".encodeToByteArray(), "salt".encodeToByteArray(), 2, 32)))
        assertEquals("c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a", Hex.encode(Pbkdf2.hmacSha256("password".encodeToByteArray(), "salt".encodeToByteArray(), 4096, 32)))
    }
    private val key = h("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f")
    private val nonce = h("070000004041424344454647")
    private val aad = h("50515253c0c1c2c3c4c5c6c7")
    private val plain = "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.".encodeToByteArray()
    @Test fun chachaPolyRfc8439() {
        val sealed = ChaCha20Poly1305.seal(key, nonce, aad, plain)
        assertEquals("d31a8d34648e60db7b86afbc53ef7ec2a4aded51296e08fea9e2b5a736ee62d63dbea45e8ca9671282fafb69da92728b1a71de0a9e060b2905d6a5b67ecd3b3692ddbd7f2d778b8c9803aee328091b58fab324e4fad675945585808b4831d7bc3ff4def08e4b7a9de576d26586cec64b6116", Hex.encode(sealed.copyOf(sealed.size - 16)))
        assertEquals("1ae10b594f09e26a7e902ecbd0600691", Hex.encode(sealed.copyOfRange(sealed.size - 16, sealed.size)))
        assertContentEquals(plain, ChaCha20Poly1305.open(key, nonce, aad, sealed))
    }
    @Test fun chachaPolyRejectsTampering() {
        val sealed = ChaCha20Poly1305.seal(key, nonce, aad, plain)
        for (i in listOf(0, 5, sealed.size / 2, sealed.size - 1)) { val bad = sealed.copyOf(); bad[i] = (bad[i].toInt() xor 1).toByte(); assertNull(ChaCha20Poly1305.open(key, nonce, aad, bad), "flip $i") }
        assertNull(ChaCha20Poly1305.open(key, nonce, byteArrayOf(1), sealed)); assertNull(ChaCha20Poly1305.open(key, h("070000004041424344454648"), aad, sealed))
        assertNull(ChaCha20Poly1305.open(key, nonce, aad, ByteArray(5)))
    }
    @Test fun chachaPolyEdgeLengths() {
        for (n in listOf(0, 1, 15, 16, 17, 63, 64, 65, 1000, 16384)) { val p = ByteArray(n) { (it * 7).toByte() }; assertContentEquals(p, ChaCha20Poly1305.open(key, nonce, ByteArray(0), ChaCha20Poly1305.seal(key, nonce, ByteArray(0), p)), "len $n") }
    }
}

class Sha256StreamTest {
    @Test fun incrementalMatchesOneShotForAnyChunking() {
        val data = ByteArray(10_007) { (it * 13 + 5).toByte() }; val one = Sha256.digest(data)
        for (chunk in listOf(1, 7, 63, 64, 65, 1000, 4096)) { val s = Sha256.Stream(); var i = 0; while (i < data.size) { val n = minOf(chunk, data.size - i); s.update(data, i, n); i += n }; assertContentEquals(one, s.digest(), "chunk $chunk") }
        for (n in listOf(0, 55, 56, 57, 63, 64, 119, 120)) assertEquals(Hex.encode(Sha256.digest(ByteArray(n))), Hex.encode(Sha256.Stream().also { it.update(ByteArray(n)) }.digest()), "len $n")
    }
}
