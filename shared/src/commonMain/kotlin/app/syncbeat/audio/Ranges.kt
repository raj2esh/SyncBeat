package app.syncbeat.audio

/** Set of received byte ranges for a track being streamed (merged, bounded by track size). */
class RangeSet(val size: Long) {
    private val r = ArrayList<LongArray>() // sorted, disjoint [start,end)
    val received: Long get() = r.sumOf { it[1] - it[0] }
    val complete get() = size > 0 && r.size == 1 && r[0][0] == 0L && r[0][1] == size
    val ranges: List<LongArray> get() = r.map { it.copyOf() }

    fun add(start: Long, end: Long) {
        val s = start.coerceAtLeast(0); val e = end.coerceAtMost(size); if (e <= s) return
        var ns = s; var ne = e; val out = ArrayList<LongArray>(); var placed = false
        for (x in r) {
            if (x[1] < ns) out.add(x) else if (x[0] > ne) { if (!placed) { out.add(longArrayOf(ns, ne)); placed = true }; out.add(x) } else { ns = minOf(ns, x[0]); ne = maxOf(ne, x[1]) }
        }
        if (!placed) out.add(longArrayOf(ns, ne)); r.clear(); r.addAll(out)
    }
    fun contains(start: Long, end: Long): Boolean = r.any { it[0] <= start && it[1] >= end }
    /** Number of contiguous bytes available starting at [pos] (0 if none). */
    fun contiguousFrom(pos: Long): Long = r.firstOrNull { it[0] <= pos && it[1] > pos }?.let { it[1] - pos } ?: 0
    /** First missing range at or after [from], or null if everything from there is present. */
    fun firstGap(from: Long = 0): LongArray? {
        var cur = from
        for (x in r) { if (x[1] <= cur) continue; if (x[0] > cur) return longArrayOf(cur, minOf(x[0], size)); cur = x[1] }
        return if (cur < size) longArrayOf(cur, size) else null
    }
}

/**
 * Decides what to request next so memory/network stay bounded. Bytes are fetched in order starting just behind the playhead and never more than
 * [lookaheadBytes] ahead of it (so bulk transfer does not hog the link that clock-sync shares); holes left behind the playhead are filled last.
 * At most [maxInFlightBytes] are outstanding, which also bounds queueing delay on the host's socket.
 */
class ChunkPlanner(private val chunk: Int = 32 * 1024, private val maxInFlightBytes: Long = 96 * 1024, private val lookaheadBytes: Long = 3L * 1024 * 1024, private val behindBytes: Long = 256L * 1024) {
    /** Returns the next (offset,length) to request, or null if the window is full / nothing is needed yet. [playPos] = estimated byte offset of the playhead. */
    fun next(have: RangeSet, playPos: Long, inFlightBytes: Long): LongArray? {
        if (have.complete || inFlightBytes >= maxInFlightBytes) return null
        val ahead = have.firstGap(maxOf(0L, playPos - behindBytes))
        fun slice(g: LongArray) = longArrayOf(g[0], minOf(chunk.toLong(), g[1] - g[0]))
        if (ahead != null) return if (ahead[0] <= playPos + lookaheadBytes) slice(ahead) else null
        val hole = have.firstGap(0) ?: return null
        return slice(hole)
    }
}
