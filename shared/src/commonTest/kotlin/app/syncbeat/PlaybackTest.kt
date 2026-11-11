package app.syncbeat

import app.syncbeat.audio.*
import app.syncbeat.playback.*
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.*

class PlaybackTest {
    // ---------- timeline / commands ----------
    @Test fun timelinePosition() {
        val t = Timeline(true, anchorHostUs = 1_000_000, anchorPositionUs = 5_000_000)
        assertEquals(5_000_000, t.positionAt(1_000_000)); assertEquals(7_500_000, t.positionAt(3_500_000))
        assertEquals(5_000_000, Timeline(false, 1_000_000, 5_000_000).positionAt(9_999_999))
        assertEquals(5_500_000, Timeline(true, 0, 5_000_000, 1.0).positionAt(500_000))
    }
    @Test fun staleAndDuplicateCommandsAreRejected() {
        val g = CommandGate(); assertTrue(g.accept(1)); assertTrue(g.accept(2)); assertEquals(CommandGate.Verdict.DUPLICATE, g.check(2)); assertFalse(g.accept(2))
        assertEquals(CommandGate.Verdict.STALE, g.check(1)); assertFalse(g.accept(1)); assertTrue(g.accept(5)); assertFalse(g.accept(4))
        assertEquals(5, g.lastSeq)
    }
    @Test fun startLeadTimeIsMeasuredNotFixed() {
        assertEquals(600_000, StartPlanner.leadTimeUs(emptyList()))
        val good = StartPlanner.leadTimeUs(listOf(StartPlanner.Peer(8_000, 150)))
        val bad = StartPlanner.leadTimeUs(listOf(StartPlanner.Peer(8_000, 150), StartPlanner.Peer(400_000, 1200)))
        assertTrue(bad > good); assertEquals(458_000L.coerceAtLeast(600_000), good); assertEquals(1_900_000, bad)
        assertEquals(8_000_000, StartPlanner.leadTimeUs(listOf(StartPlanner.Peer(20_000_000, 0))))
    }

    // ---------- drift correction ----------
    /** Simulated player: position advances at (device speed error) * (commanded rate). [bias] models the sensor's static offset. */
    private class SimPlayer(var pos: Double, val clockErr: Double) { var rate = 1.0; var seeks = 0; var rateChanges = 0
        fun advance(us: Long) { pos += us * rate * (1 + clockErr) }
        fun apply(a: DriftAction) { when (a) { is DriftAction.SetRate -> { rate = a.rate; rateChanges++ }; is DriftAction.SeekTo -> { pos = a.positionUs.toDouble(); rate = 1.0; seeks++ }; DriftAction.None -> {} } }   // SyncPlayer resets the speed on every seek
    }
    private class Run(val player: SimPlayer, val errs: List<Long>, val c: DriftController)
    /** Plays [seconds]; at [injectAtSec] the player jumps by [injectUs] (a stall / lost frames). [bias] is a constant sensor offset, [noise] uniform jitter. */
    private fun run(injectUs: Long, injectAtSec: Int, clockErrPpm: Double, seconds: Int, noiseUs: Double = 0.0, bias: Long = 0, rnd: Random = Random(5)): Run {
        val c = DriftController(); val p = SimPlayer(0.0, clockErrPpm * 1e-6); var now = 0L; val errs = ArrayList<Long>()
        repeat(seconds * 10) { i ->
            now += 100_000; p.advance(100_000); if (i == injectAtSec * 10) p.pos += injectUs
            val measured = p.pos + bias + (if (noiseUs > 0) (rnd.nextDouble() - 0.5) * 2 * noiseUs else 0.0)
            p.apply(c.update(now, measured.toLong(), now - 0 + 0)); errs.add((p.pos - now).toLong())
        }
        return Run(p, errs, c)
    }
    @Test fun leavesAlignedPlayerAloneEvenWithLargeStaticSensorBias() { val r = run(0, 0, 0.0, 60, bias = -100_000); assertEquals(0, r.player.rateChanges); assertEquals(0, r.player.seeks) }
    @Test fun leavesTinyErrorAlone() { val r = run(3_000, 30, 0.0, 60); assertEquals(0, r.player.rateChanges); assertEquals(0, r.player.seeks) }
    @Test fun slewsOutModerateErrorWithoutSeeking() {
        val r = run(60_000, 30, 0.0, 150); assertEquals(0, r.player.seeks)
        assertTrue(abs(r.errs.last()) < 12_000, "final error ${r.errs.last()}"); assertTrue(r.errs.drop(300).maxOf { abs(it) } <= 62_000, "never worse than the injected error")
        assertTrue(abs(r.c.rate - 1.0) < 0.0016, "rate settles at 1.0 (was ${r.c.rate})")
    }
    @Test fun fastDeviceIsSlowedAndSlowDeviceIsSpedUp() {
        val ahead = run(40_000, 30, 0.0, 150).player; val behind = run(-40_000, 30, 0.0, 150).player
        assertEquals(0, ahead.seeks); assertEquals(0, behind.seeks)
        assertTrue(abs(ahead.pos - 150_000_000) < 14_000, "ahead ${ahead.pos - 150_000_000}"); assertTrue(abs(behind.pos - 150_000_000) < 14_000, "behind ${behind.pos - 150_000_000}")
    }
    @Test fun seeksOnceForLargeLossThenReBaselinesAndStaysQuiet() {
        val r = run(900_000, 30, 0.0, 90); assertEquals(1, r.player.seeks); assertTrue(abs(r.errs.last()) < 12_000, "after seek ${r.errs.last()}")
    }
    @Test fun seekTargetIsTheTrueExpectedPositionDespiteSensorBias() {
        val r = run(-900_000, 30, 0.0, 90, bias = 70_000); assertEquals(1, r.player.seeks); assertTrue(abs(r.errs.last()) < 12_000, "true error after seek with biased sensor: ${r.errs.last()}")
    }
    @Test fun singleBadReadingDoesNotCauseASeekOrASlew() {
        val c = DriftController(); var now = 0L; val acts = ArrayList<DriftAction>()
        repeat(60) { now += 400_000; acts += c.update(now, if (it == 30) now + 900_000 else now, now) }
        assertTrue(acts.all { it == DriftAction.None }, "one wild reading must not move anything: ${acts.filter { it != DriftAction.None }}")
    }
    /** Shape measured on a real phone: reported position is a +-100 ms sawtooth around the true position. The controller must not chase it. */
    @Test fun doesNotChaseRealPhoneSawtoothNoise() {
        val c = DriftController(); var now = 0L; var seeks = 0; var rateChanges = 0; var maxDev = 0.0
        repeat(300) { n -> now += 400_000; val phase = (now % 7_200_000) / 7_200_000.0; val saw = ((phase - 0.5) * 220_000).toLong() - 100_000   // sawtooth + static bias
            when (val a = c.update(now, now + saw, now)) { is DriftAction.SeekTo -> seeks++; is DriftAction.SetRate -> { rateChanges++; maxDev = maxOf(maxDev, abs(a.rate - 1.0)) }; else -> {} } }
        assertEquals(0, seeks); assertTrue(rateChanges <= 6, "rate changed $rateChanges times chasing noise"); assertTrue(maxDev < 0.004, "speed strayed to $maxDev")
    }
    @Test fun correctsGenuineOffsetHiddenInTheSawtooth() {
        var now = 0L; val c = DriftController(); val p = SimPlayer(0.0, 0.0); var seeks = 0
        repeat(700) { i -> now += 400_000; p.advance(400_000); if (i == 100) p.pos += 90_000
            val phase = (now % 7_200_000) / 7_200_000.0; val saw = (phase - 0.5) * 220_000
            val a = c.update(now, (p.pos + saw - 100_000).toLong(), now); p.apply(a); if (a is DriftAction.SeekTo) seeks++ }
        assertEquals(0, seeks); assertTrue(abs(p.pos - now) < 30_000, "residual ${p.pos - now}")
    }
    @Test fun rateNeverLeavesConfiguredBounds() {
        val c = DriftController(DriftConfig(maxRateDelta = 0.01)); var now = 0L
        repeat(60) { now += 400_000; c.update(now, now, now) }   // baseline
        for (e in listOf(150_000L, -150_000L, 100_000L, -100_000L)) { repeat(25) { now += 400_000; (c.update(now, now + e, now) as? DriftAction.SetRate)?.let { assertTrue(it.rate in 0.99..1.01) } } }
    }
    @Test fun holdsSyncAgainstRealisticCrystalDriftAndMeasurementNoise() {
        val r = run(0, 0, 150.0, 240, noiseUs = 4_000.0)
        assertEquals(0, r.player.seeks); val tail = r.errs.takeLast(200); assertTrue(tail.all { abs(it) < 25_000 }, "max tail error ${tail.maxOf { abs(it) }}"); assertTrue(r.player.rate in 0.98..1.02)
    }
    @Test fun latencyCompensation() { val l = LatencyProfile(reportedUs = 30_000, calibrationUs = 12_000); assertEquals(1_000_000 - 42_000, l.audiblePositionUs(1_000_000)) }

    // ---------- ranges / chunk planning ----------
    @Test fun rangeSetMergesAndFindsGaps() {
        val r = RangeSet(1000); r.add(0, 100); r.add(200, 300); assertEquals(200, r.received); assertFalse(r.complete)
        assertContentEquals(longArrayOf(100, 200), r.firstGap(0)); r.add(100, 200); assertEquals(1, r.ranges.size); assertContentEquals(longArrayOf(300, 1000), r.firstGap(0))
        assertEquals(300, r.contiguousFrom(0)); assertEquals(0, r.contiguousFrom(500)); r.add(250, 1000); assertTrue(r.complete); assertNull(r.firstGap(0))
        r.add(-5, 5000); assertEquals(1000, r.received) // clamped, no overflow
    }
    @Test fun rangeSetHandlesDuplicatesAndOverlaps() {
        val r = RangeSet(100); r.add(10, 20); r.add(10, 20); r.add(15, 30); r.add(5, 12); assertEquals(25, r.received); assertEquals(1, r.ranges.size)
    }
    @Test fun chunkPlannerIsBoundedAndFollowsThePlayhead() {
        val p = ChunkPlanner(chunk = 1000, maxInFlightBytes = 3000, lookaheadBytes = 10_000, behindBytes = 2000); val r = RangeSet(100_000)
        assertContentEquals(longArrayOf(0, 1000), p.next(r, 0, 0)); assertNull(p.next(r, 0, 3000))
        r.add(0, 10_000); assertContentEquals(longArrayOf(10_000, 1000), p.next(r, 0, 0)); r.add(10_000, 11_000)
        assertNull(p.next(r, 0, 0), "11_000 is beyond playhead+lookahead")
        assertContentEquals(longArrayOf(11_000, 1000), p.next(r, 5_000, 0), "playhead moved, window slides")
    }
    @Test fun chunkPlannerDownloadsAWholeLongFileAsThePlayheadAdvances() {
        // Regression (found on a real phone): a 7 MB file stopped downloading at ~4 MB because the playhead was always passed as 0.
        val size = 7_056_044L; val p = ChunkPlanner(); val r = RangeSet(size); var play = 0L; var steps = 0
        while (!r.complete) { val q = p.next(r, play, 0); if (q == null) { play += 200_000; if (play > size + 1_000_000) break; continue }; r.add(q[0], q[0] + q[1]); steps++; if (steps > 1_000_000) break }
        assertTrue(r.complete, "file must be fully fetched, received ${r.received}")
    }
    @Test fun chunkPlannerFillsHolesBehindThePlayheadLast() {
        val p = ChunkPlanner(chunk = 1000, lookaheadBytes = 5_000, behindBytes = 0); val r = RangeSet(20_000); r.add(2_000, 20_000)
        assertContentEquals(longArrayOf(0, 1000), p.next(r, 15_000, 0)); r.add(0, 2_000); assertNull(p.next(r, 15_000, 0)); assertTrue(r.complete)
    }
}
