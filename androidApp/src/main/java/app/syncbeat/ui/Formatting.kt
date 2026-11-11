package app.syncbeat.ui

import java.util.Calendar
import kotlin.math.abs

fun fmtTime(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "%d:%02d".format(s / 60, s % 60) }
fun fmtUs(us: Long?): String = when { us == null -> "—"; abs(us) >= 10_000 -> "%.1f ms".format(us / 1000.0); abs(us) >= 1000 -> "%.2f ms".format(us / 1000.0); else -> "$us µs" }
fun fmtSigned(us: Long?): String = when { us == null -> "—"; else -> (if (us >= 0) "+" else "−") + fmtUs(abs(us)) }
fun greeting(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) { in 5..11 -> "Good morning"; in 12..16 -> "Good afternoon"; in 17..21 -> "Good evening"; else -> "Late night listening" }
