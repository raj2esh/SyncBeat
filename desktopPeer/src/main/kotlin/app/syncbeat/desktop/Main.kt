package app.syncbeat.desktop

import app.syncbeat.core.*
import app.syncbeat.protocol.*
import app.syncbeat.room.*
import app.syncbeat.security.JoinInfo
import app.syncbeat.security.Sha256
import kotlinx.coroutines.*
import java.io.File
import java.net.NetworkInterface

private fun lanIp(): String = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.isVirtual }
    .flatMap { it.inetAddresses.toList() }.firstOrNull { it is java.net.Inet4Address && it.isSiteLocalAddress }?.hostAddress ?: "127.0.0.1"

private fun arg(a: Array<String>, k: String, d: String? = null) = a.indexOf(k).let { if (it >= 0 && it + 1 < a.size) a[it + 1] else d }

fun main(a: Array<String>) = runBlocking {
    when (a.firstOrNull()) {
        "gen-signal" -> { TestSignal.write(File(a[1]), a.getOrNull(2)?.toInt() ?: 40); println("wrote ${a[1]}") }
        "host" -> host(a)
        "play-local" -> playLocal(a)
        "guest" -> guest(a)
        else -> println("usage: gen-signal OUT.wav | host --wav F [--channel -1|0|1] [--latency-us N] [--name N] [--auto-after N] | guest --uri URI [--host IP --port P] [--channel C] [--latency-us N]")
    }
}

private suspend fun host(a: Array<String>): Unit = coroutineScope {
    val file = File(arg(a, "--wav")!!); val bytes = file.readBytes()
    val info = TrackInfo("trk-" + file.name.hashCode().toUInt(), file.nameWithoutExtension, "SyncBeat desktop", "", (bytes.size - 44L) * 1000 / (44100 * 4), bytes.size.toLong(), Hex.encode(Sha256.digest(bytes)), "audio/wav")
    val clock = SystemMicroClock; val join = JoinInfo(JoinInfo.newRoomId(), JoinInfo.newCode(), lanIp(), 0)
    val port = JvmWavPort(clock, arg(a, "--channel", "-1")!!.toInt(), arg(a, "--latency-us", "40000")!!.toLong())
    val hostBuf = TrackBuffer(info, MemoryStorage(bytes.size)).also { it.storage.write(0, bytes); it.ranges.add(0, bytes.size.toLong()) }
    val player = SyncPlayer(this, clock, { clock.nowMicros() }, { it }, port, { if (it == info.id) hostBuf else null }, log = { println("HOSTPLAYER $it") }); player.start()
    val src = object : TrackSource { override val info = info; override suspend fun read(offset: Long, length: Int) = bytes.copyOfRange(offset.toInt(), (offset + length).toInt()) }
    val hs = HostSession(this, clock, join, "Desktop room", DeviceInfo("desktop-host", arg(a, "--name", "Laptop")!!, "jvm"), { if (it == info.id) src else null }, player)
    hs.start(); val uri = join.copy(port = hs.port).toUri()
    println("ROOM_URI $uri"); println("CODE ${join.displayCode}  ADDRESS ${lanIp()}:${hs.port}")
    launch { hs.events.collect { println("EVENT $it") } }
    launch { while (true) { delay(1000); hs.devices.value.filter { !it.isHost }.forEach { d -> d.status?.let { s -> println("STATUS ${d.info.name} state=${s.state} err=${s.driftUs}us clockUnc=${s.clockUncertaintyUs}us drift=${"%.1f".format(s.driftPpm)}ppm rate=${s.rate}") } } } }
    hs.setQueue(listOf(info))
    val auto = arg(a, "--auto-after")?.toInt()
    if (auto != null) { while (hs.devices.value.size - 1 < auto) delay(200); delay(3000); println("AUTOPLAY"); hs.play() }
    launch(Dispatchers.IO) { while (true) { val l = readlnOrNull() ?: break; when (val c = l.trim().split(" ")) { listOf("play") -> hs.play(); listOf("pause") -> hs.pause(); listOf("quit") -> { hs.close(); System.exit(0) }; else -> if (c[0] == "seek") hs.seek(c[1].toLong() * 1000) } } }
    awaitCancellation()
}

private suspend fun guest(a: Array<String>): Unit = coroutineScope {
    val clock = SystemMicroClock
    // --discover CODE: find the room via the UDP broadcast beacon (the same one the phone advertises), then join with the typed code.
    val j: JoinInfo; var discoveredHost: String? = null; var discoveredPort = 0
    val disc = arg(a, "--discover")
    if (disc != null) {
        println("listening for room beacons on UDP 47474 ...")
        val (rid, host, port) = withContext(Dispatchers.IO) { java.net.DatagramSocket(null).use { s -> s.reuseAddress = true; s.bind(java.net.InetSocketAddress(47474)); s.soTimeout = 15000
            val buf = ByteArray(1024); val p = java.net.DatagramPacket(buf, buf.size); s.receive(p); val txt = String(p.data, 0, p.length)
            println("beacon from ${p.address.hostAddress}: $txt"); val rid = Regex("\"rid\":\"([0-9a-f]+)\"").find(txt)!!.groupValues[1]; val port = Regex("\"p\":(\\d+)").find(txt)!!.groupValues[1].toInt()
            Triple(rid, p.address.hostAddress!!, port) } }
        j = JoinInfo(rid, JoinInfo.normalizeCode(disc)!!); discoveredHost = host; discoveredPort = port
    } else j = JoinInfo.parse(arg(a, "--uri")!!)!!
    val port = JvmWavPort(clock, arg(a, "--channel", "-1")!!.toInt(), arg(a, "--latency-us", "40000")!!.toLong())
    val g = GuestSession(this, clock, DeviceInfo("desktop-" + secureRandomBytes(3).let { Hex.encode(it) }, arg(a, "--name", "Laptop-guest")!!, "jvm"), j, arg(a, "--host") ?: discoveredHost ?: j.hostHint!!, arg(a, "--port")?.toInt() ?: (if (discoveredPort != 0) discoveredPort else j.port), port, { MemoryStorage(it.sizeBytes.toInt()) })
    g.start(); launch { g.state.collect { println("GUEST_STATE $it") } }
    launch { while (true) { delay(2000); val e = g.clockEstimate(); println("CLOCK offset=${e?.offsetUs?.toLong()}us unc=${e?.uncertaintyUs}us drift=${e?.driftPpm?.let { "%.1f".format(it) }}ppm err=${g.player.lastErrorUs}us rate=${g.player.rate}") } }
    awaitCancellation()
}

/** Diagnostic: play a WAV through the same port the host uses, starting 600 ms from now, for [seconds]. */
private suspend fun playLocal(a: Array<String>) {
    val bytes = File(arg(a, "--wav")!!).readBytes(); val clock = SystemMicroClock
    val info = TrackInfo("x", "x", "", "", 40_000, bytes.size.toLong(), "", "audio/wav")
    val buf = TrackBuffer(info, MemoryStorage(bytes.size)).also { it.storage.write(0, bytes); it.ranges.add(0, bytes.size.toLong()) }
    val port = JvmWavPort(clock, arg(a, "--channel", "-1")!!.toInt(), arg(a, "--latency-us", "40000")!!.toLong())
    port.prepare(buf, 0); println("prepared"); port.startAt(clock.nowMicros() + 600_000, 0); println("started")
    repeat((arg(a, "--seconds", "6")!!.toInt()) * 2) { delay(500); println("audible=${port.audiblePositionUs()}") }
    port.stop(); println("done")
}
