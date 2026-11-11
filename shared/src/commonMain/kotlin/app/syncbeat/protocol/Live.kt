package app.syncbeat.protocol

import app.syncbeat.core.ByteReader
import app.syncbeat.core.ByteWriter

/**
 * Live audio mode: the host streams what any app is playing (a movie in another player, a game...) as raw 16-bit PCM,
 * and guests play it a fixed delay after it was captured, aligned through the same clock estimate as normal playback.
 * Packet body (inside the AEAD frame, Kind.LIVE): seq(i64) captureHostUs(i64) pcm...
 */
class LivePacket(val seq: Long, val captureHostUs: Long, val pcm: ByteArray) {
    fun encode(): ByteArray { val w = ByteWriter(pcm.size + 16); w.i64(seq); w.i64(captureHostUs); w.bytes(pcm); return w.toByteArray() }
    companion object {
        const val MAX_PCM = 64 * 1024
        fun decode(b: ByteArray): LivePacket? = try {
            val r = ByteReader(b); val seq = r.i64(); val t = r.i64(); val d = r.rest()
            if (seq < 0 || d.isEmpty() || d.size > MAX_PCM || d.size % 2 != 0) null else LivePacket(seq, t, d)
        } catch (e: IllegalArgumentException) { null }
    }
}

/**
 * Decides when each live packet is handed to the audio device. A packet captured at host time T should be *audible* at
 * localFor(T) + targetLatency (minus the guest's calibration). The device adds its own queue and output delay, so a packet is written when
 * (now + queued audio + output latency) reaches that moment. Too early: wait. Too late by more than [maxLateUs]: drop it, which skips ahead and
 * keeps the delay constant instead of letting it grow after a network stall or clock drift.
 */
class LivePlayout(val targetLatencyUs: Long, private val maxLateUs: Long = 40_000, private val maxQueue: Int = 150) {
    private val q = ArrayDeque<LivePacket>()
    @kotlin.concurrent.Volatile var dropped = 0L; private set
    @kotlin.concurrent.Volatile var played = 0L; private set
    @kotlin.concurrent.Volatile var lastErrorUs = 0L; private set
    val queued: Int get() = q.size

    fun offer(p: LivePacket) { synchronized(q) { if (q.size >= maxQueue) { q.removeFirst(); dropped++ }; q.addLast(p) } }
    fun clear() = synchronized(q) { q.clear() }

    /** The next packet to write right now, or null (nothing due yet). [calibrationUs] > 0 means this device's sound is late, so it plays earlier. */
    fun poll(nowLocalUs: Long, localFor: (Long) -> Long?, portBufferedUs: Long, outputLatencyUs: Long, calibrationUs: Long = 0): LivePacket? {
        synchronized(q) {
            while (true) {
                val head = q.firstOrNull() ?: return null
                val local = localFor(head.captureHostUs) ?: return null          // no clock estimate yet: hold packets
                val desiredAudible = local + targetLatencyUs - calibrationUs
                val err = (nowLocalUs + portBufferedUs + outputLatencyUs) - desiredAudible
                lastErrorUs = err
                if (err < -2_000) return null
                q.removeFirst()
                if (err > maxLateUs) { dropped++; continue }
                played++; return head
            }
        }
    }
}
