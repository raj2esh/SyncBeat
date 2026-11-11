package app.syncbeat

import app.syncbeat.core.*
import app.syncbeat.protocol.*
import app.syncbeat.room.*
import app.syncbeat.security.JoinInfo
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.test.*

/** Simulated sound device queue: bytes written are heard after the queued audio plus a fixed (partly unknown) output delay. Packet seq is stored in the first 4 bytes. */
class SimLivePort(private val clock: MicroClock, private val offsetUs: Long, private val ppm: Double, private val outUs: Long, private val unmodeledUs: Long = 0) : LivePort {
    @Volatile private var queueEnd = 0L
    val audibleTrueUs = ConcurrentHashMap<Int, Long>()
    var opened = false; var closed = false
    private fun trueOf(local: Long) = ((local - offsetUs) / (1 + ppm * 1e-6)).toLong()
    override fun open(sampleRate: Int, channels: Int) { opened = true }
    override fun write(pcm: ByteArray) {
        val now = clock.nowMicros(); val start = maxOf(now, queueEnd); queueEnd = start + pcm.size / 4 * 1_000_000L / 48_000
        val seq = (pcm[0].toInt() and 0xFF) or ((pcm[1].toInt() and 0xFF) shl 8) or ((pcm[2].toInt() and 0xFF) shl 16)
        audibleTrueUs[seq] = trueOf(start + outUs + unmodeledUs)
    }
    override fun bufferedUs() = maxOf(0L, queueEnd - clock.nowMicros())
    override fun outputLatencyUs() = outUs
    override fun setVolume(volume: Float, muted: Boolean) {}
    override fun close() { closed = true }
}

class LiveTest {
    private fun frame(seq: Int) = ByteArray(3840).also { it[0] = seq.toByte(); it[1] = (seq shr 8).toByte(); it[2] = (seq shr 16).toByte() }
    private fun <T> rt(block: suspend CoroutineScope.() -> T): T = runBlocking(Dispatchers.Default) { withTimeout(120_000) { block() } }

    @Test fun twoGuestsHearTheSameMomentAtTheTargetDelay() = rt {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val join = JoinInfo(JoinInfo.newRoomId(), JoinInfo.newCode()); val hostClock = SimMicroClock(0, 0.0)
        val host = HostSession(scope, hostClock, join, "live", DeviceInfo("h", "Host", "jvm"), { null }, null); host.start()
        class G(val port: SimLivePort, val session: GuestSession)
        fun guest(name: String, off: Long, ppm: Double, out: Long): G {
            val clk = SimMicroClock(off, ppm); val lp = SimLivePort(clk, off, ppm, out)
            val s = GuestSession(scope, clk, DeviceInfo("d-$name", name, "sim"), join, "127.0.0.1", host.port, SimPort(clk), { MemoryStorage(it.sizeBytes.toInt()) }, livePort = lp)
            s.start(); return G(lp, s)
        }
        val a = guest("a", -5_000_000, -60.0, 30_000); val b = guest("b", 777_000_000, 80.0, 90_000)
        withTimeout(15_000) { while (host.devices.value.size < 3) delay(50) }
        host.startLive(targetLatencyMs = 250)
        withTimeout(10_000) { while (!(a.session.liveActive.value && b.session.liveActive.value)) delay(50) }
        delay(3000)                                   // let the clock estimates settle
        val sentAt = ConcurrentHashMap<Int, Long>()
        for (i in 0 until 250) { val t = hostClock.nowMicros(); sentAt[i] = t; host.sendLive(frame(i), t); delay(20) }
        delay(1500)
        val common = (50 until 250).filter { a.port.audibleTrueUs.containsKey(it) && b.port.audibleTrueUs.containsKey(it) }
        assertTrue(common.size > 150, "both guests should play almost everything, got ${common.size}")
        val spread = common.map { abs(a.port.audibleTrueUs[it]!! - b.port.audibleTrueUs[it]!!) }.sorted()
        val delays = common.map { a.port.audibleTrueUs[it]!! - sentAt[it]!! }.sorted()
        println("LIVE spread p95=${spread[(spread.size * 0.95).toInt()]}us max=${spread.last()}us; delay median=${delays[delays.size / 2]}us p5=${delays[delays.size / 20]} p95=${delays[(delays.size * 0.95).toInt()]}; dropped a=${a.session.liveDropped} b=${b.session.liveDropped}")
        assertTrue(spread[(spread.size * 0.95).toInt()] < 15_000, "guests differ by more than 15 ms")
        assertTrue(abs(delays[delays.size / 2] - 250_000) < 20_000, "delay should sit at the 250 ms target (unknown output latency aside), was ${delays[delays.size / 2]}")
        host.stopLive(); withTimeout(5_000) { while (a.session.liveActive.value) delay(50) }; assertTrue(a.port.closed)
        scope.cancel()
    }

    @Test fun guestJoiningMidMovieStartsHearingIt() = rt {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val join = JoinInfo(JoinInfo.newRoomId(), JoinInfo.newCode()); val hostClock = SimMicroClock(0, 0.0)
        val host = HostSession(scope, hostClock, join, "live", DeviceInfo("h", "Host", "jvm"), { null }, null); host.start(); host.startLive(targetLatencyMs = 200)
        val sender = scope.launch { var i = 0; while (isActive) { host.sendLive(frame(i++), hostClock.nowMicros()); delay(20) } }
        delay(500)
        val clk = SimMicroClock(1234, 20.0); val lp = SimLivePort(clk, 1234, 20.0, 40_000)
        val g = GuestSession(scope, clk, DeviceInfo("late", "Late", "sim"), join, "127.0.0.1", host.port, SimPort(clk), { MemoryStorage(it.sizeBytes.toInt()) }, livePort = lp); g.start()
        withTimeout(15_000) { while (lp.audibleTrueUs.size < 30) delay(50) }
        assertTrue(g.liveActive.value); sender.cancel(); scope.cancel()
    }

    @Test fun packetRoundTripAndHostileInput() {
        val p = LivePacket(7, 123456789L, ByteArray(3840) { it.toByte() }); val d = LivePacket.decode(p.encode())!!
        assertEquals(7, d.seq); assertEquals(123456789L, d.captureHostUs); assertContentEquals(p.pcm, d.pcm)
        assertNull(LivePacket.decode(ByteArray(5))); assertNull(LivePacket.decode(LivePacket(1, 1, ByteArray(3)).encode()))   // odd byte count
        assertNull(LivePacket.decode(LivePacket(1, 1, ByteArray(LivePacket.MAX_PCM + 2)).encode()))
    }

    @Test fun playoutWaitsWhenEarlyAndDropsWhenLate() {
        val po = LivePlayout(200_000, maxLateUs = 40_000); val id: (Long) -> Long? = { it }
        po.offer(LivePacket(0, 1_000_000, ByteArray(4)))
        assertNull(po.poll(1_000_000, id, 0, 30_000))                       // audible at 1.2 s: far too early
        assertNotNull(po.poll(1_170_000, id, 0, 30_000))                    // now + out latency == target: write
        po.offer(LivePacket(1, 1_020_000, ByteArray(4)))
        assertNull(po.poll(1_300_000, id, 0, 30_000)?.also { fail("a packet 110 ms late must be dropped") }); assertEquals(1, po.dropped)
        assertNull(po.poll(0, { null }, 0, 0))                                // no clock estimate: nothing plays
    }

    @Test fun playoutKeepsOrderAndBoundsQueue() {
        val po = LivePlayout(100_000, maxQueue = 5); repeat(8) { po.offer(LivePacket(it.toLong(), it * 20_000L, ByteArray(4))) }
        assertEquals(5, po.queued); assertEquals(3, po.dropped)
        assertEquals(3L, po.poll(1_000_000_000, { it }, 0, 0)?.let { 3L } ?: -1)   // only the newest packets remain
    }
}
