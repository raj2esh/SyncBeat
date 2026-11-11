package app.syncbeat

import app.syncbeat.core.*
import app.syncbeat.playback.LatencyProfile
import app.syncbeat.protocol.*
import app.syncbeat.room.*
import app.syncbeat.security.JoinInfo
import app.syncbeat.sync.SyncQuality
import kotlinx.coroutines.*
import kotlin.math.abs
import kotlin.test.*

/** End-to-end over REAL TCP sockets on loopback, with per-device simulated clocks (offset + crystal drift) and simulated audio devices. */
class IntegrationTest {
    private val tracks = mapOf("t1" to FakeTrack.make("t1", 120), "t2" to FakeTrack.make("t2", 120, 200))

    private class Rig(val scope: CoroutineScope) {
        val join = JoinInfo(JoinInfo.newRoomId(), JoinInfo.newCode())
        val hostClock = SimMicroClock(0, 0.0)
        val hostPort = SimPort(hostClock, audioPpm = 25.0)
        lateinit var host: HostSession; lateinit var hostPlayer: SyncPlayer
        val guests = ArrayList<Pair<GuestSession, SimPort>>()
        suspend fun start(tracks: Map<String, FakeTrack>) {
            val hostBuffers = HashMap<String, TrackBuffer>()
            tracks.values.forEach { t -> hostBuffers[t.info.id] = TrackBuffer(t.info, MemoryStorage(t.bytes.size)).also { it.storage.write(0, t.bytes); it.ranges.add(0, t.bytes.size.toLong()) } }
            hostPlayer = SyncPlayer(scope, hostClock, { hostClock.nowMicros() }, { it }, hostPort, { hostBuffers[it] }); hostPlayer.start()
            host = HostSession(scope, hostClock, join, "Test room", DeviceInfo("host", "Host", "jvm"), { tracks[it] }, hostPlayer)
            host.start()
        }
        fun addGuest(name: String, offsetUs: Long, ppm: Double, audioPpm: Double, unmodeled: Long = 0, code: String = join.code): Pair<GuestSession, SimPort> {
            val clock = SimMicroClock(offsetUs, ppm); val port = SimPort(clock, audioPpm, unmodeled)
            val g = GuestSession(scope, clock, DeviceInfo("dev-$name", name, "sim"), join.copy(code = code), "127.0.0.1", host.port, port, { MemoryStorage(it.sizeBytes.toInt()) })
            guests += g to port; g.start(); return g to port
        }
        fun hostHeard() = hostPort.heardPositionUs()
        /** Max |guest - host| over all guests right now, in us (what an ideal microphone array would see). */
        fun spread(): Long? { val h = hostHeard() ?: return null; val e = guests.mapNotNull { it.second.heardPositionUs()?.let { p -> abs(p - h) } }; return if (e.size == guests.size) e.maxOrNull() else null }
    }

    private suspend fun waitFor(timeoutMs: Long, what: String, cond: () -> Boolean) { var t = 0L; while (!cond()) { delay(50); t += 50; if (t > timeoutMs) fail("timeout waiting for $what") } }
    private suspend fun measure(rig: Rig, ms: Long): List<Long> { val v = ArrayList<Long>(); var t = 0L; while (t < ms) { rig.spread()?.let { v.add(it) }; delay(100); t += 100 }; return v }

    private fun <T> rt(block: suspend CoroutineScope.() -> T): T = runBlocking(Dispatchers.Default) { withTimeout(180_000) { block() } }

    @Test fun threeDevicesWithDifferentClocksPlayInSync() = rt {
        val job = SupervisorJob(); val rig = Rig(CoroutineScope(coroutineContext + job)); rig.start(tracks)
        rig.addGuest("a", offsetUs = -3_217_000, ppm = -80.0, audioPpm = 40.0)
        rig.addGuest("b", offsetUs = 9_999_000_000, ppm = 40.0, audioPpm = -60.0)
        rig.addGuest("c", offsetUs = 123_456, ppm = 120.0, audioPpm = 90.0)
        waitFor(15_000, "all connected") { rig.host.devices.value.size == 4 }
        rig.host.setQueue(listOf(tracks["t1"]!!.info, tracks["t2"]!!.info)); delay(500)
        rig.host.play()
        waitFor(15_000, "all playing") { rig.spread() != null }
        delay(3000)
        val errs = measure(rig, 12_000)
        val sorted = errs.sorted(); val p95 = sorted[(sorted.size * 0.95).toInt()]
        println("SYNC 3 guests: n=${errs.size} median=${sorted[sorted.size / 2]}us p95=${p95}us max=${sorted.last()}us")
        assertTrue(p95 < 25_000, "p95 spread $p95 us"); assertTrue(sorted.last() < 60_000, "max spread ${sorted.last()}")
        rig.guests.forEach { (g, p) -> assertEquals(0, p.seeks, "no seeks needed in steady state"); assertNotNull(g.clockEstimate()); assertTrue(g.clockEstimate()!!.uncertaintyUs < 10_000) }
        val tracksOk = rig.guests.all { (g, _) -> g.buffers["t1"]?.verified == true }; assertTrue(tracksOk, "all guests verified track hash")
        rig.host.close(); job.cancel()
    }

    @Test fun pauseSeekResumeStayCoordinated() = rt {
        val job = SupervisorJob(); val rig = Rig(CoroutineScope(coroutineContext + job)); rig.start(tracks)
        rig.addGuest("a", 777_000, 30.0, -20.0); rig.addGuest("b", -5_000_000, -50.0, 70.0)
        waitFor(15_000, "joined") { rig.host.devices.value.size == 3 }; rig.host.setQueue(listOf(tracks["t1"]!!.info)); delay(500); rig.host.play()
        waitFor(15_000, "playing") { rig.spread() != null }; delay(2500)
        rig.host.pause(); delay(1500)
        assertTrue(rig.guests.all { !it.second.isPlaying } && !rig.hostPort.isPlaying, "everyone paused")
        val held = rig.guests.map { it.second.heldPositionUs } + rig.hostPort.heldPositionUs
        assertTrue(held.max() - held.min() < 15_000, "paused positions agree: ${held.max() - held.min()}us")
        rig.host.seek(60_000_000); delay(300); rig.host.play(); waitFor(10_000, "resumed") { rig.spread() != null }; delay(3000)
        val e = measure(rig, 4000).sorted(); println("SYNC after seek/resume p95=${e[(e.size * .95).toInt()]}us")
        assertTrue(e[(e.size * .95).toInt()] < 30_000); val pos = rig.hostHeard()!!; assertTrue(pos in 60_000_000..70_000_000, "host position $pos")
        rig.host.close(); job.cancel()
    }

    @Test fun lateJoinerCatchesUpMidTrack() = rt {
        val job = SupervisorJob(); val rig = Rig(CoroutineScope(coroutineContext + job)); rig.start(tracks)
        rig.addGuest("a", 100_000, 10.0, 0.0); waitFor(15_000, "a") { rig.host.devices.value.size == 2 }; rig.host.setQueue(listOf(tracks["t1"]!!.info)); delay(500); rig.host.play()
        waitFor(15_000, "playing") { rig.spread() != null }; delay(5000)
        val late = rig.addGuest("late", -42_000_000, -70.0, 55.0)
        waitFor(20_000, "late guest audible") { late.second.isPlaying && late.second.audiblePositionUs() != null }
        delay(4000); val e = measure(rig, 4000).sorted(); println("SYNC late joiner p95=${e[(e.size * .95).toInt()]}us")
        assertTrue(e[(e.size * .95).toInt()] < 40_000, "late joiner spread")
        rig.host.close(); job.cancel()
    }

    @Test fun dropAndReconnectResumesWithoutHostAction() = rt {
        val job = SupervisorJob(); val rig = Rig(CoroutineScope(coroutineContext + job)); rig.start(tracks)
        val (g, _) = rig.addGuest("a", 5_000, 20.0, 10.0); rig.addGuest("b", 8_000, -20.0, 0.0)
        waitFor(15_000, "joined") { rig.host.devices.value.size == 3 }; rig.host.setQueue(listOf(tracks["t1"]!!.info)); delay(500); rig.host.play()
        waitFor(15_000, "playing") { rig.spread() != null }; delay(2500)
        g.dropConnection()
        waitFor(20_000, "reconnect") { g.reconnects >= 1 && g.state.value == GuestState.CONNECTED }
        delay(4000); val e = measure(rig, 3000).sorted(); println("SYNC after reconnect p95=${e[(e.size * .95).toInt()]}us reconnects=${g.reconnects}")
        assertTrue(e[(e.size * .95).toInt()] < 40_000)
        rig.host.close(); job.cancel()
    }

    @Test fun wrongCodeIsRejectedAndNeverGetsAudio() = rt {
        val job = SupervisorJob(); val rig = Rig(CoroutineScope(coroutineContext + job)); rig.start(tracks)
        val bad = if (rig.join.code.startsWith("A")) "B" + rig.join.code.drop(1) else "A" + rig.join.code.drop(1)
        val (g, _) = rig.addGuest("intruder", 0, 0.0, 0.0, code = bad)
        waitFor(15_000, "rejected") { g.state.value == GuestState.ENDED }
        assertNotNull(g.endReason.value); assertEquals(1, rig.host.devices.value.size); assertTrue(g.buffers.isEmpty())
        rig.host.close(); job.cancel()
    }

    @Test fun hostCloseEndsGuests() = rt {
        val job = SupervisorJob(); val rig = Rig(CoroutineScope(coroutineContext + job)); rig.start(tracks)
        val (g, _) = rig.addGuest("a", 0, 0.0, 0.0); waitFor(10_000, "joined") { rig.host.devices.value.size == 2 }
        rig.host.close(); waitFor(10_000, "guest ended") { g.state.value == GuestState.ENDED || g.state.value == GuestState.RECONNECTING }; job.cancel()
    }

    @Test fun unmodeledOutputLatencyIsInvisibleToSoftwareButHeardAcoustically() = rt {
        // Honest limitation test: a device whose speaker path is 35 ms late looks perfectly synchronised to every software metric.
        val job = SupervisorJob(); val rig = Rig(CoroutineScope(coroutineContext + job)); rig.start(tracks)
        val (g, p) = rig.addGuest("laggy", 1_000, 0.0, 0.0, unmodeled = 35_000)
        waitFor(15_000, "joined") { rig.host.devices.value.size == 2 }; rig.host.setQueue(listOf(tracks["t1"]!!.info)); delay(500); rig.host.play(); waitFor(15_000, "playing") { rig.spread() != null }; delay(5000)
        val softwareErr = abs(p.audiblePositionUs()!! - rig.hostPort.audiblePositionUs()!!); val heard = abs(p.heardPositionUs()!! - rig.hostPort.heardPositionUs()!!)
        println("software error=${softwareErr}us acoustic error=${heard}us (host audio crystal differs by 25ppm)")
        assertTrue(softwareErr < 25_000, "software believes it is in sync"); assertTrue(heard in 15_000..60_000, "but acoustically it is ~35ms late: $heard")
        rig.host.close(); job.cancel()
    }

    @Test fun manyGuestsScale() = rt {
        val n = 24
        val job = SupervisorJob(); val rig = Rig(CoroutineScope(coroutineContext + job)); rig.start(tracks)
        val rnd = java.util.Random(9)
        repeat(n) { rig.addGuest("g$it", (rnd.nextLong() % 50_000_000_000L), (rnd.nextDouble() - 0.5) * 200, (rnd.nextDouble() - 0.5) * 120) }
        waitFor(90_000, "all $n joined") { rig.host.devices.value.size == n + 1 }
        rig.host.setQueue(listOf(tracks["t1"]!!.info)); delay(1000); val t0 = monotonicMicros(); rig.host.play()
        waitFor(90_000, "all playing") { rig.spread() != null }; println("SCALE: $n guests all audible ${(monotonicMicros() - t0) / 1000} ms after play()")
        delay(8000); val e = measure(rig, 6000).sorted(); println("SCALE $n guests: median=${e[e.size / 2]}us p95=${e[(e.size * .95).toInt()]}us max=${e.last()}us")
        assertTrue(e[(e.size * .95).toInt()] < 40_000, "p95 with $n guests")
        rig.host.close(); job.cancel()
    }
}

/** Regression: many concurrent senders on ONE connection must never produce out-of-order cipher counters (found on a real phone). */
class ConcurrentSendTest {
    @Test fun concurrentSendersKeepFramesOrderedAndAuthenticated() = runBlocking(Dispatchers.Default) { withTimeout(60_000) {
        val key = app.syncbeat.security.Handshake.pairingKey("r", "ABCDEFGH"); val nG = app.syncbeat.security.Handshake.newNonce(); val nH = app.syncbeat.security.Handshake.newNonce()
        val listener = app.syncbeat.net.TcpListener.bind(this); var server: app.syncbeat.net.FrameConnection? = null
        val accept = launch { listener.accept().collect { server = it; return@collect } }
        val client = app.syncbeat.net.TcpConnector.connect(this, "127.0.0.1", listener.port)
        while (server == null) delay(10)
        server!!.install(app.syncbeat.security.Handshake.hostCipher(key, nG, nH)); client.install(app.syncbeat.security.Handshake.guestCipher(key, nG, nH))
        val total = 4 * 300
        val receiver = async { var n = 0; while (n < total) { server!!.receive() ?: break; n++ }; n }
        coroutineScope { repeat(4) { w -> launch { repeat(300) { i -> client.send(if (i % 3 == 0) Kind.AUDIO else Kind.CONTROL, ByteArray(if (i % 3 == 0) 20_000 else 40) { w.toByte() }) } } } }
        assertEquals(total, receiver.await()); client.close(); listener.close(); accept.cancel()
    } }
}

/** Regression (real phone): the estimator is written by the network loop and read by UI/drift/status threads at the same time. */
class EstimatorConcurrencyTest {
    @Test fun concurrentAddAndEstimateNeverThrows() {
        val e = app.syncbeat.sync.ClockEstimator(); val stop = java.util.concurrent.atomic.AtomicBoolean(false); val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val readers = (1..4).map { Thread { try { while (!stop.get()) { e.estimate(); e.sampleCount } } catch (t: Throwable) { errors += t } }.also { it.start() } }
        val writer = Thread { try { var t = 0L; repeat(200_000) { e.add(app.syncbeat.sync.ClockSample(t, t + 5_000, t + 5_010, t + 20_000)); t += 150_000; if (it % 5000 == 0) e.reset() } } catch (t: Throwable) { errors += t } }.also { it.start() }
        writer.join(); stop.set(true); readers.forEach { it.join() }
        assertTrue(errors.isEmpty(), "concurrent access failed: ${errors.firstOrNull()}")
    }
}

/** The host can retune a guest's sound delay live; the guest stores it, re-aligns, and reports it back. */
class RemoteLatencyTest {
    @Test fun hostSetsGuestLatencyAndItIsAppliedAndReported() = runBlocking(Dispatchers.Default) { withTimeout(120_000) {
        val track = FakeTrack.make("t1", 120); val job = SupervisorJob(); val scope = CoroutineScope(coroutineContext + job)
        val join = JoinInfo(JoinInfo.newRoomId(), JoinInfo.newCode()); val hostClock = SimMicroClock(0, 0.0); val hostPort = SimPort(hostClock)
        val hb = TrackBuffer(track.info, MemoryStorage(track.bytes.size)).also { it.storage.write(0, track.bytes); it.ranges.add(0, track.bytes.size.toLong()) }
        val hp = SyncPlayer(scope, hostClock, { hostClock.nowMicros() }, { it }, hostPort, { hb }); hp.start()
        val host = HostSession(scope, hostClock, join, "r", DeviceInfo("host", "Host", "jvm"), { track }, hp); host.start()
        var applied = Int.MIN_VALUE; var calib = 0
        val gClock = SimMicroClock(5_000_000, 20.0); val gPort = SimPort(gClock)
        val g = GuestSession(scope, gClock, DeviceInfo("g1", "G", "sim"), join, "127.0.0.1", host.port, gPort, { MemoryStorage(it.sizeBytes.toInt()) }, onSetLatency = { applied = it; calib = it }, calibrationMs = { calib })
        g.start()
        var t = 0L; while (host.devices.value.size < 2 && t < 15_000) { delay(50); t += 50 }
        host.setQueue(listOf(track.info)); delay(500); host.play(); t = 0; while (!gPort.isPlaying && t < 15_000) { delay(50); t += 50 }
        host.setGuestLatency("g1", 37)
        t = 0; while (applied != 37 && t < 10_000) { delay(50); t += 50 }
        assertEquals(37, applied)
        t = 0; while (host.devices.value.firstOrNull { it.info.id == "g1" }?.status?.calibrationMs != 37 && t < 10_000) { delay(100); t += 100 }
        assertEquals(37, host.devices.value.first { it.info.id == "g1" }.status?.calibrationMs)
        host.setGuestLatency("g1", 9999); t = 0; while (applied != 300 && t < 10_000) { delay(50); t += 50 }; assertEquals(300, applied, "clamped to +-300 ms")
        host.close(); job.cancel()
    } }
}
