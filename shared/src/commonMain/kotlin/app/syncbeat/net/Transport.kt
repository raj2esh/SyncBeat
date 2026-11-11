package app.syncbeat.net

import app.syncbeat.core.ByteReader
import app.syncbeat.core.ByteWriter
import app.syncbeat.protocol.*
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.*
import io.ktor.utils.io.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the transport layer knows about a peer on the network. Discovery (mDNS / Bonjour / beacon) produces these. */
data class RoomAdvert(val roomId: String, val roomName: String, val hostName: String, val host: String, val port: Int, val transport: String, val protocol: Int = PROTOCOL_VERSION)

/** Platform discovery: mDNS/NSD on Android, Bonjour on iOS, UDP beacon as a universal fallback. Implemented per platform. */
interface RoomDiscovery {
    /** Emits the current set of visible rooms (updated as they appear/disappear). */
    fun discoverRooms(): Flow<List<RoomAdvert>>
    /** Starts advertising [advert]; the returned handle stops it. */
    suspend fun advertiseRoom(advert: RoomAdvert): AutoCloseable
}

enum class ConnectionStatus { CONNECTING, HANDSHAKING, CONNECTED, CLOSED }

/** A framed, optionally encrypted, duplex connection. sendMessage/receiveMessage/sendAudioData from the spec map onto send()/receive(). */
interface FrameConnection {
    val remote: String
    val transportName: String
    val status: StateFlow<ConnectionStatus>
    suspend fun send(kind: Int, payload: ByteArray)
    /** Next frame, or null when the connection closed. Throws on protocol violations (oversized frame, bad authentication). */
    suspend fun receive(): Pair<Int, ByteArray>?
    fun install(cipher: FrameCipher)
    fun markConnected()
    suspend fun close()
}

class ProtocolViolation(msg: String) : Exception(msg)

suspend fun FrameConnection.sendMsg(m: Msg) = send(Kind.CONTROL, m.encode())
suspend fun FrameConnection.receiveMsg(): Msg? {
    while (true) { val (k, p) = receive() ?: return null; if (k == Kind.CONTROL) return try { decodeMsg(p) } catch (e: Exception) { throw ProtocolViolation("bad control message") } }
}

/** TCP implementation on ktor-network (same code on Android, iOS and JVM). */
class TcpConnection(private val socket: Socket, override val remote: String, private val scope: CoroutineScope) : FrameConnection {
    private val input = socket.openReadChannel(); private val output = socket.openWriteChannel(autoFlush = false)
    private val writeLock = Mutex()
    private var cipher: FrameCipher? = null
    private val _status = MutableStateFlow(ConnectionStatus.HANDSHAKING)
    override val status: StateFlow<ConnectionStatus> = _status
    override val transportName = "tcp"

    override fun install(cipher: FrameCipher) { this.cipher = cipher }
    override fun markConnected() { _status.value = ConnectionStatus.CONNECTED }

    override suspend fun send(kind: Int, payload: ByteArray) {
        if (payload.size + 1 > MAX_FRAME) throw ProtocolViolation("frame too large to send")
        // Sealing (which assigns the replay counter) and writing MUST happen under one lock, otherwise concurrent senders can put
        // counter N+1 on the wire before N and the receiver correctly rejects N as a replay.
        writeLock.withLock {
            try {
                val body = cipher?.seal(kind, payload) ?: ByteArray(payload.size + 1).also { it[0] = kind.toByte(); payload.copyInto(it, 1) }
                val w = ByteWriter(body.size + 4); w.u32(body.size.toLong()); w.bytes(body)
                output.writeByteArray(w.toByteArray()); output.flush()
            } catch (e: Exception) { closeQuietly(); throw e }
        }
    }

    override suspend fun receive(): Pair<Int, ByteArray>? {
        val head = try { input.readByteArray(4) } catch (e: Exception) { closeQuietly(); return null }
        val len = ByteReader(head).u32()
        if (len <= 0 || len > MAX_FRAME + 64) { closeQuietly(); throw ProtocolViolation("illegal frame length $len") }
        val body = try { input.readByteArray(len.toInt()) } catch (e: Exception) { closeQuietly(); return null }
        val c = cipher
        if (c == null) return (body[0].toInt() and 0xFF) to body.copyOfRange(1, body.size)
        return c.open(body) ?: run { closeQuietly(); throw ProtocolViolation("authentication failed or replayed frame") }
    }

    private fun closeQuietly() { _status.value = ConnectionStatus.CLOSED; try { socket.close() } catch (_: Exception) {} }
    override suspend fun close() = closeQuietly()
}

class TcpListener private constructor(private val scope: CoroutineScope, private val selector: SelectorManager, private val server: ServerSocket) {
    val port: Int get() = (server.localAddress as InetSocketAddress).port
    fun accept(): Flow<FrameConnection> = flow {
        while (currentCoroutineContext().isActive) {
            val s = try { server.accept() } catch (e: Exception) { break }
            emit(TcpConnection(s, (s.remoteAddress as? InetSocketAddress)?.hostname ?: "?", scope))
        }
    }
    fun close() { try { server.close() } catch (_: Exception) {}; selector.close() }
    companion object {
        suspend fun bind(scope: CoroutineScope, host: String = "0.0.0.0", port: Int = 0): TcpListener {
            val sel = SelectorManager(Dispatchers.Default)
            return TcpListener(scope, sel, aSocket(sel).tcp().bind(InetSocketAddress(host, port)))
        }
    }
}

object TcpConnector {
    private val selector = SelectorManager(Dispatchers.Default)
    suspend fun connect(scope: CoroutineScope, host: String, port: Int, timeoutMs: Long = 4000): FrameConnection =
        withTimeout(timeoutMs) { TcpConnection(aSocket(selector).tcp().connect(InetSocketAddress(host, port)) { noDelay = true }, host, scope) }
}
