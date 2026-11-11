package app.syncbeat.sync

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One NTP-style exchange, all in microseconds.
 *  t1 requester clock when request sent, t2 responder clock on receipt, t3 responder clock when reply sent, t4 requester clock on receipt.
 *  offset = host - local = ((t2 - t1) + (t3 - t4)) / 2     delay = (t4 - t1) - (t3 - t2)
 * Assumes symmetric path delay; asymmetry of A microseconds biases the offset by A/2 and is included in the reported uncertainty bound (delay/2).
 */
data class ClockSample(val t1: Long, val t2: Long, val t3: Long, val t4: Long) {
    val offsetUs: Double get() = ((t2 - t1) + (t3 - t4)) / 2.0
    val delayUs: Long get() = (t4 - t1) - (t3 - t2)
    /** Requester-clock time at the middle of the exchange. */
    val localMidUs: Long get() = (t1 + t4) / 2
    val valid: Boolean get() = delayUs >= 0 && t4 >= t1 && t3 >= t2
}

data class ClockEstimate(
    val offsetUs: Double, val refLocalUs: Long, val driftPpm: Double, val uncertaintyUs: Long, val samplesUsed: Int, val totalSamples: Int, val minDelayUs: Long
) {
    /** Host time corresponding to a local time. */
    fun hostFor(localUs: Long): Long = localUs + (offsetUs + driftPpm * 1e-6 * (localUs - refLocalUs)).toLong()
    /** Local time at which the host clock reads [hostUs]. */
    fun localFor(hostUs: Long): Long { var l = hostUs - offsetUs.toLong(); repeat(2) { l = hostUs - (offsetUs + driftPpm * 1e-6 * (l - refLocalUs)).toLong() }; return l }
}

/**
 * Robust offset+drift estimator.
 *  1. keep the last [window] valid samples within [maxAgeUs];
 *  2. keep only the lowest-delay fraction (queueing delay is what makes samples inaccurate);
 *  3. discard offset outliers (> 3.5 MAD from the median);
 *  4. fit offset(t) = a + b*t by least squares when the data spans long enough to measure drift, otherwise use the median offset.
 */
class ClockEstimator(private val window: Int = 64, private val maxAgeUs: Long = 120_000_000, private val keepFraction: Double = 0.3, private val minForDrift: Int = 12, private val minSpanForDriftUs: Long = 40_000_000, private val maxDriftPpm: Double = 200.0) {
    // Copy-on-write snapshot: the network loop adds samples while the UI, drift loop and status loop read estimates on other threads.
    // (A shared mutable deque here threw IndexOutOfBounds on a real phone and ended the session.)
    @kotlin.concurrent.Volatile private var snapshot: List<ClockSample> = emptyList()
    @kotlin.concurrent.Volatile var rejectedCount = 0; private set
    val sampleCount get() = snapshot.size

    fun add(s: ClockSample) {
        if (!s.valid) { rejectedCount++; return }
        var next = snapshot + s
        if (next.size > window) next = next.subList(next.size - window, next.size)
        val newest = s.t4; next = next.filter { newest - it.t4 <= maxAgeUs }
        snapshot = next
    }
    fun reset() { snapshot = emptyList() }

    fun estimate(): ClockEstimate? {
        val samples = snapshot
        if (samples.isEmpty()) return null
        val byDelay = samples.sortedBy { it.delayUs }
        val keep = max(3, (samples.size * keepFraction).toInt()).coerceAtMost(samples.size)
        var best = byDelay.take(keep)
        // outlier rejection on offset
        if (best.size >= 5) {
            val med = median(best.map { it.offsetUs }); val mad = median(best.map { abs(it.offsetUs - med) }).coerceAtLeast(50.0)
            best = best.filter { abs(it.offsetUs - med) <= 3.5 * 1.4826 * mad }.ifEmpty { best }
        }
        val minDelay = byDelay.first().delayUs
        val tRef = best.maxOf { it.localMidUs }
        val span = best.maxOf { it.localMidUs } - best.minOf { it.localMidUs }
        var offset: Double; var drift = 0.0
        if (best.size >= minForDrift && span >= minSpanForDriftUs) {
            val n = best.size; val xs = best.map { (it.localMidUs - tRef).toDouble() }; val ys = best.map { it.offsetUs }
            val mx = xs.average(); val my = ys.average()
            var sxx = 0.0; var sxy = 0.0; for (i in 0 until n) { sxx += (xs[i] - mx) * (xs[i] - mx); sxy += (xs[i] - mx) * (ys[i] - my) }
            val slope = if (sxx > 0) sxy / sxx else 0.0
            val raw = slope * 1e6
            // Real crystals are within ~100 ppm. A fit outside the plausible range is noise (e.g. Wi-Fi jitter), not drift: ignore it.
            drift = if (kotlin.math.abs(raw) > maxDriftPpm) 0.0 else raw
            offset = my + drift * 1e-6 * (0 - mx)         // value at tRef
        } else offset = median(best.map { it.offsetUs })
        // uncertainty: half the best round-trip (asymmetry bound) + scatter of the kept samples around the model
        var ss = 0.0; for (s in best) { val pred = offset + drift * 1e-6 * (s.localMidUs - tRef); ss += (s.offsetUs - pred) * (s.offsetUs - pred) }
        val rms = sqrt(ss / best.size)
        val unc = (minDelay / 2.0 + rms).toLong()
        return ClockEstimate(offset, tRef, drift, unc, best.size, samples.size, minDelay)
    }

    private fun median(v: List<Double>): Double { val s = v.sorted(); return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2 }
}

/** Honest quality bands derived from the *measured* uncertainty and measured playback drift; never invented. */
enum class SyncQuality(val label: String) { EXCELLENT("Excellent"), GOOD("Good"), RECOVERING("Recovering"), UNSYNCED("Unsynchronized") }
object SyncQualityRater {
    fun rate(hasClock: Boolean, uncertaintyUs: Long, playbackErrorUs: Long?, recentlyCorrecting: Boolean): SyncQuality {
        if (!hasClock) return SyncQuality.UNSYNCED
        val err = playbackErrorUs?.let { abs(it) }
        return when {
            uncertaintyUs > 50_000 || (err != null && err > 150_000) -> SyncQuality.UNSYNCED
            recentlyCorrecting && (err == null || err > 20_000) -> SyncQuality.RECOVERING
            uncertaintyUs <= 5_000 && (err == null || err <= 15_000) -> SyncQuality.EXCELLENT
            uncertaintyUs <= 20_000 && (err == null || err <= 40_000) -> SyncQuality.GOOD
            else -> SyncQuality.RECOVERING
        }
    }
}

/** Adaptive probe schedule: dense at the start (to converge quickly), sparse once stable (saves battery/network). */
class ProbeSchedule(private val fastCount: Int = 16, private val fastIntervalMs: Long = 150, private val slowMs: Long = 5_000, private val steadyMs: Long = 20_000) {
    private var sent = 0
    fun nextDelayMs(uncertaintyUs: Long?, driftPpm: Double): Long {
        sent++
        if (sent <= fastCount) return fastIntervalMs
        // Noisy link / not yet converged: keep probing about once a second so the lowest-delay filter always has fresh clean samples.
        if (uncertaintyUs == null || uncertaintyUs > 8_000) return 1_000
        if (uncertaintyUs > 3_000 || kotlin.math.abs(driftPpm) > 100) return slowMs
        return steadyMs
    }
    fun reset() { sent = 0 }
}
