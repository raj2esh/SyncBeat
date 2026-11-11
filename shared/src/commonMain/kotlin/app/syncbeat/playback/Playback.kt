package app.syncbeat.playback

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The single source of truth for "where should playback be, in host time". Pure function of the anchor. */
data class Timeline(val playing: Boolean, val anchorHostUs: Long, val anchorPositionUs: Long, val rate: Double = 1.0) {
    fun positionAt(hostUs: Long): Long = if (!playing) anchorPositionUs else anchorPositionUs + ((hostUs - anchorHostUs) * rate).toLong()
    companion object { val STOPPED = Timeline(false, 0, 0) }
}

/** Stale / duplicate command rejection. Commands carry a session-wide strictly increasing sequence number. */
class CommandGate {
    var lastSeq = -1L; private set
    enum class Verdict { ACCEPT, DUPLICATE, STALE }
    fun check(seq: Long): Verdict = when { seq == lastSeq -> Verdict.DUPLICATE; seq < lastSeq -> Verdict.STALE; else -> Verdict.ACCEPT }
    fun accept(seq: Long): Boolean = if (check(seq) == Verdict.ACCEPT) { lastSeq = seq; true } else false
    fun reset(seq: Long = -1) { lastSeq = seq }
}

/** Chooses how far in the future the coordinated start is, from *measured* conditions (never a fixed constant). */
object StartPlanner {
    data class Peer(val rttP95Us: Long, val prepMs: Long)
    fun leadTimeUs(peers: List<Peer>, minLeadUs: Long = 600_000, maxLeadUs: Long = 8_000_000, marginUs: Long = 300_000): Long {
        if (peers.isEmpty()) return minLeadUs
        val worstRtt = peers.maxOf { it.rttP95Us }; val worstPrep = peers.maxOf { it.prepMs } * 1000
        // message must arrive (one-way ~ rtt/2, take rtt for safety), the guest must prepare, then margin.
        return (worstRtt + worstPrep + marginUs).coerceIn(minLeadUs, maxLeadUs)
    }
}

data class DriftConfig(
    val deadbandUs: Long = 10_000,           // filtered error inside this: do nothing (rate back to 1.0)
    val engageUs: Long = 20_000,             // rate correction starts above this (hysteresis)
    val seekUs: Long = 200_000,              // filtered error beyond this: a seek is cheaper than slewing
    val maxRateDelta: Double = 0.015,        // +-1.5% speed (pitch-preserving time-stretch on the player)
    val catchUpSeconds: Double = 5.0,        // aim to remove the error over this horizon (gentle: actuator + sensor are laggy)
    val minSeekIntervalUs: Long = 3_000_000, // never seek more often than this
    val windowUs: Long = 24_000_000,         // measurement filter window (several periods of the sensor noise)
    val minSamples: Int = 4,                 // need this many readings before acting
    val trim: Double = 0.25,                 // trimmed mean: ignore the lowest/highest 25% of readings
    val seekConfirm: Int = 2,                // consecutive filtered evaluations beyond seekUs before seeking
    val baselineSamples: Int = 30,           // readings used to define the "aligned" reference after each (re)start
    val baselineMinAgeUs: Long = 20_000_000  // ... collected over at least this long (several periods of the sensor noise)
)

sealed interface DriftAction {
    data object None : DriftAction
    data class SetRate(val rate: Double) : DriftAction
    data class SeekTo(val positionUs: Long) : DriftAction
}

/**
 * Keeps one player on the host timeline, using only CHANGES in the position sensor relative to a baseline.
 *
 * Why: measured on a real phone, the player's reported position is a +-100 ms sawtooth with a static bias of ~100 ms, while the actual sound
 * (recorded with a microphone) stayed within 0.5 ms of constant over a minute. An absolute closed loop on that sensor made sync WORSE.
 * So: the coordinated start aligns the device (open loop, accurate); the first [DriftConfig.baselineSamples] readings after it define
 * "aligned" (cancelling the sensor's static bias); afterwards only a real change from that baseline is corrected, on a robust windowed
 * trimmed mean, with slew for moderate error and one seek for gross error. error = actual - expected - baseline (positive = AHEAD).
 */
class DriftController(private val cfg: DriftConfig = DriftConfig()) {
    private val times = ArrayDeque<Long>(); private val base = ArrayDeque<Long>()
    private var correcting = false; private var currentRate = 1.0
    private var bigCount = 0; private var lastSeekUs = Long.MIN_VALUE / 2
    private var filtered = 0.0; private var baseline: Double? = null; private var startedAt = Long.MIN_VALUE
    /** Position shift this controller has already produced via speed changes (microseconds); samples are stored with it removed, so the
     *  filter estimates the uncorrected offset and never lags or overshoots because of its own corrections. */
    private var shift = 0.0; private var lastNow = Long.MIN_VALUE
    val isCorrecting get() = correcting
    val rate get() = currentRate
    val smoothedErrorUs get() = filtered.toLong()
    val baselineUs get() = baseline?.toLong()

    fun reset() { times.clear(); base.clear(); filtered = 0.0; correcting = false; currentRate = 1.0; bigCount = 0; shift = 0.0; lastNow = Long.MIN_VALUE; baseline = null; startedAt = Long.MIN_VALUE }

    private fun trimmedMean(): Double { val s = base.sorted(); val cut = (s.size * cfg.trim).toInt(); return s.subList(cut, s.size - cut).ifEmpty { s }.average() }

    fun update(nowUs: Long, actualPosUs: Long, expectedPosUs: Long): DriftAction {
        if (startedAt == Long.MIN_VALUE) startedAt = nowUs
        if (lastNow != Long.MIN_VALUE) shift += (currentRate - 1.0) * (nowUs - lastNow); lastNow = nowUs
        times.addLast(nowUs); base.addLast((actualPosUs - expectedPosUs - shift).toLong())
        while (times.isNotEmpty() && nowUs - times.first() > cfg.windowUs) { times.removeFirst(); base.removeFirst() }
        if (base.size < cfg.minSamples) return DriftAction.None
        if (baseline == null) {
            if (base.size < cfg.baselineSamples || nowUs - startedAt < cfg.baselineMinAgeUs) return DriftAction.None
            baseline = trimmedMean()                 // the device is, by construction of the scheduled start, aligned right now
            return DriftAction.None
        }
        val bl = baseline!!
        filtered = trimmedMean() + shift - bl; val err = filtered; val a = abs(err)

        if (a > cfg.seekUs) {
            bigCount++
            if (bigCount >= cfg.seekConfirm && nowUs - lastSeekUs >= cfg.minSeekIntervalUs) {
                lastSeekUs = nowUs; bigCount = 0; correcting = true
                val target = expectedPosUs                      // seek commands are in TRUE position; the sensor bias does not enter
                times.clear(); base.clear(); shift = 0.0; currentRate = 1.0; baseline = null; startedAt = nowUs   // re-baseline after a seek
                return DriftAction.SeekTo(target)
            }
            return DriftAction.None
        }
        bigCount = 0
        if (!correcting && a < cfg.engageUs) return DriftAction.None
        if (correcting && a <= cfg.deadbandUs) { correcting = false; if (currentRate != 1.0) { currentRate = 1.0; return DriftAction.SetRate(1.0) }; return DriftAction.None }
        correcting = true
        val target = 1.0 + (-err / (cfg.catchUpSeconds * 1e6)).coerceIn(-cfg.maxRateDelta, cfg.maxRateDelta)
        if (abs(target - currentRate) < 0.001) return DriftAction.None
        currentRate = target; return DriftAction.SetRate(target)
    }
}

/** Per-device output latency: platform-reported part + user/auto calibrated part. Positive = this device's sound is late by that much. */
data class LatencyProfile(val reportedUs: Long = 0, val calibrationUs: Long = 0) {
    val totalUs get() = reportedUs + calibrationUs
    /** The player position that is audible *now* lags the reported position by the output latency. */
    fun audiblePositionUs(reportedPositionUs: Long) = reportedPositionUs - totalUs
}
