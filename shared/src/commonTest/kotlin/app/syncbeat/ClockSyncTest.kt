package app.syncbeat

import app.syncbeat.sync.*
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.*

/** A device clock: local = offset + trueTime * (1 + ppm*1e-6). */
class SimClock(val offsetUs: Long, val ppm: Double) { fun at(trueUs: Long): Long = offsetUs + (trueUs * (1 + ppm * 1e-6)).toLong() }

class SimLink(private val rnd: Random, private val fwdBaseUs: Long, private val backBaseUs: Long, private val jitterMeanUs: Double, private val spikeProb: Double = 0.0, private val spikeUs: Long = 0) {
    private fun jitter(): Long { var j = (-kotlin.math.ln(1 - rnd.nextDouble()) * jitterMeanUs).toLong(); if (rnd.nextDouble() < spikeProb) j += spikeUs; return j }
    /** One exchange starting at true time [trueStartUs]; requester = guest clock [g], responder = host clock [h]. */
    fun exchange(g: SimClock, h: SimClock, trueStartUs: Long, hostProcessUs: Long = 80): ClockSample {
        val t1 = g.at(trueStartUs)
        val arrive = trueStartUs + fwdBaseUs + jitter(); val t2 = h.at(arrive)
        val send = arrive + hostProcessUs; val t3 = h.at(send)
        val back = send + backBaseUs + jitter(); val t4 = g.at(back)
        return ClockSample(t1, t2, t3, t4)
    }
}

class ClockSyncTest {
    @Test fun fourTimestampEquations() {
        // guest is 5_000_000us behind host; one-way delay 10ms each way, host holds 1ms.
        val s = ClockSample(t1 = 1_000_000, t2 = 6_010_000, t3 = 6_011_000, t4 = 1_021_000)
        assertEquals(20_000, s.delayUs)             // (t4-t1) - (t3-t2) = 21000 - 1000
        assertEquals(5_000_000.0, s.offsetUs, 1.0)  // exactly the true offset under symmetric delay
    }
    @Test fun invalidSamplesAreRejected() {
        val e = ClockEstimator(); e.add(ClockSample(100, 50, 40, 90)); e.add(ClockSample(100, 200, 300, 150))
        assertNull(e.estimate()); assertEquals(2, e.rejectedCount)
    }
    @Test fun convergesWithinJitterBoundOnNoisyWifi() {
        val rnd = Random(1); val host = SimClock(0, 0.0); val guest = SimClock(-3_217_000, 35.0)
        val link = SimLink(rnd, 2_000, 2_000, jitterMeanUs = 3_000.0)
        val e = ClockEstimator(); var t = 0L
        repeat(60) { e.add(link.exchange(guest, host, t)); t += 150_000 }
        val est = e.estimate()!!
        val trueHostMinusGuest = host.at(t) - guest.at(t)
        val err = abs(est.hostFor(guest.at(t)) - host.at(t))
        assertTrue(err < 2_000, "offset error ${err}us, true offset $trueHostMinusGuest")
        assertTrue(est.uncertaintyUs < 6_000, "uncertainty ${est.uncertaintyUs}")
        // the reported uncertainty is honest: it covers the actual error
        assertTrue(err <= est.uncertaintyUs * 2, "error $err vs uncertainty ${est.uncertaintyUs}")
    }
    @Test fun measuresClockDriftAndTracksIt() {
        val rnd = Random(7); val host = SimClock(0, 0.0); val guest = SimClock(1_000_000, 60.0) // guest runs 60ppm fast relative to host -> offset shrinks 60us/s
        val link = SimLink(rnd, 1_500, 1_500, 1_500.0)
        val e = ClockEstimator(window = 128); var t = 0L
        repeat(80) { e.add(link.exchange(guest, host, t)); t += 1_000_000 }   // 80 s, one probe per second
        val est = e.estimate()!!
        assertTrue(abs(est.driftPpm - (-60.0)) < 15.0, "drift ${est.driftPpm} ppm (expected about -60)")
        // predict 30 s past the last sample: the drift model keeps the error small, a constant offset would be ~1.8ms off
        val future = t + 30_000_000
        val errModel = abs(est.hostFor(guest.at(future)) - host.at(future))
        assertTrue(errModel < 1_500, "extrapolated error $errModel us")
    }
    @Test fun rejectsDelaySpikesAndOutliers() {
        val rnd = Random(3); val host = SimClock(0, 0.0); val guest = SimClock(42_000, 0.0)
        val link = SimLink(rnd, 2_000, 2_000, 1_000.0, spikeProb = 0.2, spikeUs = 250_000)
        val e = ClockEstimator(); var t = 0L
        repeat(80) { e.add(link.exchange(guest, host, t)); t += 200_000 }
        val est = e.estimate()!!; val err = abs(est.hostFor(guest.at(t)) - host.at(t))
        assertTrue(err < 3_000, "error with 20% spikes: $err")
    }
    @Test fun asymmetricPathBiasIsHalfTheAsymmetryAndIsBounded() {
        val rnd = Random(11); val host = SimClock(0, 0.0); val guest = SimClock(0, 0.0)
        val link = SimLink(rnd, fwdBaseUs = 8_000, backBaseUs = 2_000, jitterMeanUs = 200.0) // 6ms asymmetry -> 3ms bias
        val e = ClockEstimator(); var t = 0L; repeat(60) { e.add(link.exchange(guest, host, t)); t += 100_000 }
        val est = e.estimate()!!; val err = abs(est.hostFor(guest.at(t)) - host.at(t))
        assertTrue(err in 2_000..4_000, "bias should be about 3ms, was $err")
        assertTrue(est.uncertaintyUs >= err, "uncertainty ${est.uncertaintyUs} must bound the asymmetry bias $err (delay/2)")
    }
    @Test fun hostLocalConversionsAreInverse() {
        val e = ClockEstimate(offsetUs = 123_456.0, refLocalUs = 1_000_000, driftPpm = 40.0, uncertaintyUs = 1000, samplesUsed = 10, totalSamples = 10, minDelayUs = 2000)
        for (l in listOf(0L, 1_000_000L, 55_000_000L, 3_600_000_000L)) assertTrue(abs(e.localFor(e.hostFor(l)) - l) <= 1)
    }
    @Test fun oldSamplesExpire() {
        val e = ClockEstimator(maxAgeUs = 10_000_000); e.add(ClockSample(0, 5000, 5000, 10_000)); e.add(ClockSample(30_000_000, 30_005_000, 30_005_000, 30_010_000))
        assertEquals(1, e.sampleCount)
    }
    @Test fun qualityRatingUsesMeasurementsOnly() {
        assertEquals(SyncQuality.UNSYNCED, SyncQualityRater.rate(false, 0, null, false))
        assertEquals(SyncQuality.EXCELLENT, SyncQualityRater.rate(true, 3_000, 5_000, false))
        assertEquals(SyncQuality.GOOD, SyncQualityRater.rate(true, 12_000, 30_000, false))
        assertEquals(SyncQuality.RECOVERING, SyncQualityRater.rate(true, 3_000, 60_000, true))
        assertEquals(SyncQuality.UNSYNCED, SyncQualityRater.rate(true, 80_000, null, false))
        assertEquals(SyncQuality.UNSYNCED, SyncQualityRater.rate(true, 3_000, 400_000, false))
    }
    @Test fun probeScheduleStartsFastThenBacksOff() {
        val p = ProbeSchedule(); val first = (1..16).map { p.nextDelayMs(null, 0.0) }
        assertTrue(first.all { it == 150L }); assertEquals(1_000, p.nextDelayMs(20_000, 0.0)); assertEquals(5_000, p.nextDelayMs(5_000, 0.0)); assertEquals(20_000, p.nextDelayMs(2_000, 10.0)); assertEquals(5_000, p.nextDelayMs(2_000, 200.0))
    }
}

class ClockRobustnessTest {
    @Test fun implausibleDriftFromNoisyWifiIsIgnoredNotClamped() {
        val rnd = Random(21); val host = SimClock(0, 0.0); val guest = SimClock(500_000, 0.0)   // truly zero drift
        val link = SimLink(rnd, 3_000, 3_000, jitterMeanUs = 25_000.0, spikeProb = 0.1, spikeUs = 150_000)  // very noisy link
        val e = ClockEstimator(); var t = 0L; repeat(80) { e.add(link.exchange(guest, host, t)); t += 1_000_000 }
        val est = e.estimate()!!; assertTrue(abs(est.driftPpm) < 200.0, "drift ${est.driftPpm}")
        assertTrue(abs(est.hostFor(guest.at(t)) - host.at(t)) < 20_000)
    }
}
