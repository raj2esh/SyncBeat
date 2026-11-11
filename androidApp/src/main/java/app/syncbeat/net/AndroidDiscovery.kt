package app.syncbeat.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import app.syncbeat.protocol.PROTOCOL_VERSION
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Room discovery on Android: mDNS/NSD (type _syncbeat._tcp) plus a UDP broadcast beacon (port 47474) so non-NSD peers (the desktop
 * test peer, future iOS fallback) are found too. Both are best-effort: many routers isolate clients or block broadcast; manual code + address always works.
 */
class AndroidDiscovery(private val ctx: Context, private val scope: CoroutineScope) : RoomDiscovery {
    private val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val found = HashMap<String, Pair<RoomAdvert, Long>>()
    private val _rooms = MutableStateFlow<List<RoomAdvert>>(emptyList()); val rooms: StateFlow<List<RoomAdvert>> = _rooms
    private var lock: WifiManager.MulticastLock? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var listenJob: Job? = null; private var pruneJob: Job? = null
    private val resolveQueue = ArrayDeque<NsdServiceInfo>(); private var resolving = false
    var ownRoomId: String? = null

    override fun discoverRooms(): Flow<List<RoomAdvert>> = _rooms

    fun startDiscovery() {
        if (listenJob != null) return
        lock = wifi.createMulticastLock("syncbeat-mdns").apply { setReferenceCounted(false); acquire() }
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onServiceFound(s: NsdServiceInfo) { synchronized(resolveQueue) { resolveQueue.addLast(s) }; pump() }
            override fun onServiceLost(s: NsdServiceInfo) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
        }
        discoveryListener = l
        try { nsd.discoverServices("_syncbeat._tcp.", NsdManager.PROTOCOL_DNS_SD, l) } catch (_: Exception) {}
        listenJob = scope.launch(Dispatchers.IO) { beaconListener() }
        pruneJob = scope.launch { while (isActive) { delay(2000); prune() } }
    }
    fun stopDiscovery() {
        discoveryListener?.let { try { nsd.stopServiceDiscovery(it) } catch (_: Exception) {} }; discoveryListener = null
        listenJob?.cancel(); listenJob = null; pruneJob?.cancel(); pruneJob = null
        lock?.let { if (it.isHeld) it.release() }; lock = null; synchronized(found) { found.clear() }; _rooms.value = emptyList()
    }

    private fun pump() {
        val next = synchronized(resolveQueue) { if (resolving || resolveQueue.isEmpty()) return else { resolving = true; resolveQueue.removeFirst() } }
        try {
            @Suppress("DEPRECATION")
            nsd.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(s: NsdServiceInfo, e: Int) { synchronized(resolveQueue) { resolving = false }; pump() }
                override fun onServiceResolved(s: NsdServiceInfo) {
                    val a = s.attributes; fun at(k: String) = a[k]?.let { String(it) }
                    val rid = at("rid"); @Suppress("DEPRECATION") val host = s.host?.hostAddress
                    if (rid != null && host != null && rid != ownRoomId) add(RoomAdvert(rid, at("rn") ?: "Room", at("hn") ?: "Host", host, s.port, "mdns"))
                    synchronized(resolveQueue) { resolving = false }; pump()
                }
            })
        } catch (e: Exception) { synchronized(resolveQueue) { resolving = false } }
    }

    private fun add(a: RoomAdvert) { synchronized(found) { found[a.roomId] = a to System.currentTimeMillis() }; publish() }
    private fun prune() { val now = System.currentTimeMillis(); synchronized(found) { found.values.removeAll { now - it.second > 8000 } }; publish() }
    private fun publish() { _rooms.value = synchronized(found) { found.values.map { it.first } }.sortedBy { it.roomName } }

    // ---------------- advertising ----------------
    override suspend fun advertiseRoom(advert: RoomAdvert): AutoCloseable {
        ownRoomId = advert.roomId
        val info = NsdServiceInfo().apply { serviceName = "SyncBeat-" + advert.roomId.take(6); serviceType = "_syncbeat._tcp."; port = advert.port
            setAttribute("rid", advert.roomId); setAttribute("rn", advert.roomName.take(40)); setAttribute("hn", advert.hostName.take(40)); setAttribute("v", PROTOCOL_VERSION.toString()) }
        val reg = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}; override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}; override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }
        try { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, reg) } catch (_: Exception) {}
        val beacon = scope.launch(Dispatchers.IO) {
            val payload = JSONObject().put("rid", advert.roomId).put("rn", advert.roomName).put("hn", advert.hostName).put("p", advert.port).put("v", PROTOCOL_VERSION).toString().toByteArray()
            try { DatagramSocket().use { s -> s.broadcast = true
                while (isActive) { for (addr in broadcastAddresses()) try { s.send(DatagramPacket(payload, payload.size, addr, BEACON_PORT)) } catch (_: Exception) {}; delay(1500) } } } catch (_: Exception) {}
        }
        return AutoCloseable { beacon.cancel(); try { nsd.unregisterService(reg) } catch (_: Exception) {}; ownRoomId = null }
    }

    private fun broadcastAddresses(): List<InetAddress> = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast }.distinct()
    } catch (e: Exception) { emptyList() }

    private suspend fun beaconListener() {
        try {
            DatagramSocket(null).use { s -> s.reuseAddress = true; s.bind(java.net.InetSocketAddress(BEACON_PORT)); s.soTimeout = 1000
                val buf = ByteArray(1024)
                while (currentCoroutineContext().isActive) {
                    try { val p = DatagramPacket(buf, buf.size); s.receive(p)
                        val o = JSONObject(String(p.data, 0, p.length)); val rid = o.getString("rid")
                        if (rid != ownRoomId && o.optInt("v") == PROTOCOL_VERSION) add(RoomAdvert(rid, o.optString("rn", "Room"), o.optString("hn", "Host"), p.address.hostAddress ?: continue, o.getInt("p"), "beacon"))
                    } catch (_: java.net.SocketTimeoutException) {} catch (_: Exception) {}
                } }
        } catch (_: Exception) {}
    }
    companion object { const val BEACON_PORT = 47474
        fun localIp(): String? = try { NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { it.inetAddresses.toList() }.firstOrNull { it is java.net.Inet4Address && it.isSiteLocalAddress }?.hostAddress } catch (e: Exception) { null } }
}
