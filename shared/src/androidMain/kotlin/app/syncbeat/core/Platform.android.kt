package app.syncbeat.core
import java.security.SecureRandom
private val rng = SecureRandom()
actual fun monotonicMicros(): Long = System.nanoTime() / 1000
actual fun secureRandomBytes(n: Int): ByteArray = ByteArray(n).also { rng.nextBytes(it) }
