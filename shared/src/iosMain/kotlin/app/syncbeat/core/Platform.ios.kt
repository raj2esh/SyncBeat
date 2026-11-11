@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package app.syncbeat.core

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSProcessInfo
import platform.Security.SecRandomCopyBytes
import platform.Security.kSecRandomDefault

// NOT compiled or run in this environment (no macOS/Xcode). Needs verification on a Mac.
actual fun monotonicMicros(): Long = (NSProcessInfo.processInfo.systemUptime * 1_000_000.0).toLong()
actual fun secureRandomBytes(n: Int): ByteArray {
    val out = ByteArray(n)
    out.usePinned { check(SecRandomCopyBytes(kSecRandomDefault, n.toULong(), it.addressOf(0)) == 0) { "SecRandomCopyBytes failed" } }
    return out
}
