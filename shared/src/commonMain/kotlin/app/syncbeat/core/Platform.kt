package app.syncbeat.core

/** Monotonic microseconds. Only differences are meaningful; never compare across devices. */
expect fun monotonicMicros(): Long
/** Cryptographically secure random bytes. */
expect fun secureRandomBytes(n: Int): ByteArray

/** Injectable time source so every algorithm is testable with simulated clocks. */
fun interface MicroClock { fun nowMicros(): Long }
object SystemMicroClock : MicroClock { override fun nowMicros() = monotonicMicros() }
