package app.syncbeat

import app.syncbeat.core.*
import app.syncbeat.protocol.*
import app.syncbeat.security.*
import kotlin.test.*

class ProtocolSecurityTest {
    @Test fun messagesRoundTripThroughJson() {
        val t = TrackInfo("abc", "Song", "Artist", "Album", 183_000, 4_000_000, "ff".repeat(32), "audio/mpeg")
        val msgs = listOf<Msg>(Msg.Hello(1, "r1", "d1", "Pixel", "android", "00ff"), Msg.Ping(7, 123), Msg.Pong(7, 123, 456, 789),
            Msg.PlayAt(5, "abc", 1_000_000, 99_000_000), Msg.PauseAt(6, 2_000_000, 100_000_000), Msg.SetQueue(4, listOf(t), 0), Msg.Leave, Msg.SetLatency("d1", -12), Msg.Want("abc", 0, 32768),
            Msg.Status("d1", "playing", 1, 2, 3, 4, 5, 6.0, 1.0f), Msg.Welcome("s", "h", listOf(DeviceInfo("d1", "Pixel", "android")), RoomState(1, listOf(t), 0, false, 0, 0), 5))
        for (m in msgs) assertEquals(m, decodeMsg(m.encode()))
    }
    @Test fun unknownFieldsAreIgnoredAndGarbageIsRejected() {
        assertEquals(Msg.Ping(1, 2), decodeMsg("""{"t":"ping","id":1,"t1":2,"future":"x"}""".encodeToByteArray()))
        assertFailsWith<Exception> { decodeMsg("not json".encodeToByteArray()) }; assertFailsWith<Exception> { decodeMsg("""{"t":"unknown"}""".encodeToByteArray()) }
    }
    @Test fun crc32KnownValue() { assertEquals(0xCBF43926L, Crc32.of("123456789".encodeToByteArray())) }
    @Test fun audioChunkRoundTripAndCorruptionDetected() {
        val data = ByteArray(5000) { (it * 31).toByte() }; val c = AudioChunk(AudioChunk.hashOf("track"), 65536, data)
        val d = AudioChunk.decode(c.encode())!!; assertEquals(65536, d.offset); assertContentEquals(data, d.data)
        val bad = c.encode(); bad[bad.size - 1] = (bad[bad.size - 1].toInt() xor 1).toByte(); assertNull(AudioChunk.decode(bad)); assertNull(AudioChunk.decode(ByteArray(10)))
    }
    // ---- join info / pairing ----
    @Test fun joinInfoRoundTripAndNormalisation() {
        val j = JoinInfo("0123abcd", "K7QM4TXD", "192.168.1.20", 5050); assertEquals(j, JoinInfo.parse(j.toUri())); assertEquals("K7QM-4TXD", j.displayCode)
        assertEquals("K7QM4TXD", JoinInfo.normalizeCode("k7qm-4txd")); assertEquals("JJ3SUKOE", JoinInfo.normalizeCode("jj3s-uk0e")); assertNull(JoinInfo.normalizeCode("short")); assertNull(JoinInfo.normalizeCode("K7QM4T!D")); assertNull(JoinInfo.parse("http://x")); assertNull(JoinInfo.parse("syncbeat://join/onlyone"))
        val c = JoinInfo.newCode(); assertEquals(8, c.length); assertTrue(Base32.isValid(c)); assertNotEquals(c, JoinInfo.newCode())
    }
    private fun session(codeH: String, codeG: String): Pair<FrameCipher, FrameCipher>? {
        val room = "room1"; val kH = Handshake.pairingKey(room, codeH); val kG = Handshake.pairingKey(room, codeG)
        val nG = Handshake.newNonce(); val nH = Handshake.newNonce()
        val hp = Handshake.hostProof(kH, room, nH, nG)
        if (!constantTimeEquals(hp, Handshake.hostProof(kG, room, nH, nG))) return null        // guest rejects an impostor host
        val gp = Handshake.guestProof(kG, "dev1", nG, nH)
        if (!constantTimeEquals(gp, Handshake.guestProof(kH, "dev1", nG, nH))) return null     // host rejects an impostor guest
        return Handshake.hostCipher(kH, nG, nH) to Handshake.guestCipher(kG, nG, nH)
    }
    @Test fun handshakeSucceedsWithSameSecretAndFailsWithWrongOne() {
        assertNotNull(session("ABCDEFGH", "ABCDEFGH")); assertNull(session("ABCDEFGH", "ABCDEFGA"))
    }
    @Test fun sessionFramesAreEncryptedBidirectionalAndReplayProtected() {
        val (host, guest) = session("ABCDEFGH", "ABCDEFGH")!!
        val m = Msg.PlayAt(1, "t", 0, 5).encode()
        val f = guest.seal(Kind.CONTROL, m)
        assertFalse(f.decodeToString().contains("playat")); val (k, p) = host.open(f)!!; assertEquals(Kind.CONTROL, k); assertContentEquals(m, p)
        assertNull(host.open(f), "replay must be rejected")
        val back = host.seal(Kind.AUDIO, ByteArray(100) { 1 }); assertEquals(Kind.AUDIO, guest.open(back)!!.first)
        // reflecting a frame back to its sender must fail (direction-separated keys)
        val f2 = guest.seal(Kind.CONTROL, m); assertNull(guest.open(f2))
        val tampered = host.seal(Kind.CONTROL, m).also { it[it.size - 3] = (it[it.size - 3].toInt() xor 4).toByte() }; assertNull(guest.open(tampered))
        // reordering older counters after newer ones is dropped
        val a = guest.seal(Kind.CONTROL, m); val b = guest.seal(Kind.CONTROL, m); assertNotNull(host.open(b)); assertNull(host.open(a))
    }
    @Test fun rateLimiterLocksAfterRepeatedFailures() {
        val l = JoinRateLimiter(maxFailures = 3, windowUs = 10_000_000, lockUs = 60_000_000)
        assertTrue(l.allowed("a", 0)); l.failed("a", 1); l.failed("a", 2); assertTrue(l.allowed("a", 3)); l.failed("a", 4)
        assertFalse(l.allowed("a", 5)); assertTrue(l.allowed("b", 5)); assertTrue(l.allowed("a", 61_000_001))
        l.failed("c", 0); l.succeeded("c"); l.failed("c", 1); l.failed("c", 2); assertTrue(l.allowed("c", 3))
    }
    @Test fun secureRandomIsRandom() { assertNotEquals(Hex.encode(secureRandomBytes(16)), Hex.encode(secureRandomBytes(16))); assertEquals(16, secureRandomBytes(16).size) }
}

class MusicSourceTest {
    @Test fun onlyTheLocalSourceIsOfferedAndNoOnlineSourceClaimsHostRestreaming() {
        assertEquals(listOf("local"), app.syncbeat.audio.MusicSources.all.filter { app.syncbeat.audio.MusicSources.usable(it) }.map { it.id })
        assertTrue(app.syncbeat.audio.MusicSources.online.none { it.delivery == app.syncbeat.audio.DeliveryModel.HOST_STREAMS_LOCAL_FILE })
        assertTrue(app.syncbeat.audio.MusicSources.online.all { it.note.isNotBlank() })
    }
}
