package app.syncbeat.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val PROTOCOL_VERSION = 1

/** All times named *Us are microseconds. "Host time" is the host's monotonic clock; guests convert with their ClockEstimator. */
@Serializable data class TrackInfo(val id: String, val title: String, val artist: String = "", val album: String = "", val durationMs: Long, val sizeBytes: Long, val sha256: String, val mime: String = "audio/*", val source: String = "local")
@Serializable data class DeviceInfo(val id: String, val name: String, val platform: String, val transport: String = "tcp", val joinedAtMs: Long = 0, val muted: Boolean = false, val volume: Float = 1f)
@Serializable data class RoomState(val epoch: Long, val queue: List<TrackInfo>, val index: Int, val playing: Boolean, val positionUs: Long, val anchorHostUs: Long, val repeat: String = "off", val shuffle: Boolean = false, val seq: Long = 0)

@Serializable sealed interface Msg {
    // ---- handshake (plaintext frames) ----
    @Serializable @SerialName("hello") data class Hello(val v: Int, val roomId: String, val deviceId: String, val name: String, val platform: String, val nonce: String) : Msg
    @Serializable @SerialName("challenge") data class Challenge(val nonce: String, val proof: String) : Msg
    @Serializable @SerialName("auth") data class Auth(val proof: String) : Msg
    @Serializable @SerialName("reject") data class Reject(val reason: String) : Msg
    // ---- session (AEAD frames) ----
    @Serializable @SerialName("welcome") data class Welcome(val sessionId: String, val hostDeviceId: String, val roster: List<DeviceInfo>, val state: RoomState, val hostNowUs: Long, val roomName: String = "") : Msg
    @Serializable @SerialName("ping") data class Ping(val id: Long, val t1: Long) : Msg
    @Serializable @SerialName("pong") data class Pong(val id: Long, val t1: Long, val t2: Long, val t3: Long) : Msg
    @Serializable @SerialName("roster") data class Roster(val devices: List<DeviceInfo>) : Msg
    // ---- playback commands (host -> guests). seq strictly increases per session ----
    @Serializable @SerialName("setqueue") data class SetQueue(val seq: Long, val queue: List<TrackInfo>, val index: Int) : Msg
    @Serializable @SerialName("playat") data class PlayAt(val seq: Long, val trackId: String, val positionUs: Long, val startHostUs: Long) : Msg
    @Serializable @SerialName("pauseat") data class PauseAt(val seq: Long, val positionUs: Long, val atHostUs: Long) : Msg
    @Serializable @SerialName("stop") data class Stop(val seq: Long) : Msg
    @Serializable @SerialName("mode") data class Mode(val seq: Long, val repeat: String, val shuffle: Boolean) : Msg
    @Serializable @SerialName("setvol") data class SetVolume(val seq: Long, val deviceId: String?, val volume: Float, val muted: Boolean) : Msg
    /** Host -> one guest: set that device's sound-delay calibration (ms, positive = its sound is late, so it starts earlier). Applied live. */
    @Serializable @SerialName("setlat") data class SetLatency(val deviceId: String, val calibrationMs: Int) : Msg
    /** Host -> guests: live audio mode begins (PCM16 little-endian, interleaved). Guests play each packet targetLatencyMs after its capture time. */
    @Serializable @SerialName("livestart") data class LiveStart(val sampleRate: Int, val channels: Int, val targetLatencyMs: Int) : Msg
    @Serializable @SerialName("livestop") data object LiveStop : Msg
    // ---- guest -> host ----
    @Serializable @SerialName("request") data class Request(val kind: String, val positionMs: Long = 0, val index: Int = -1) : Msg   // guest control request (permission-checked)
    @Serializable @SerialName("ready") data class Ready(val trackId: String, val forSeq: Long, val bufferedFraction: Float, val prepMs: Long) : Msg
    @Serializable @SerialName("status") data class Status(val deviceId: String, val state: String, val positionUs: Long, val expectedUs: Long, val driftUs: Long, val bufferMs: Long, val clockUncertaintyUs: Long, val driftPpm: Double, val rate: Float, val calibrationMs: Int = 0) : Msg
    @Serializable @SerialName("leave") data object Leave : Msg
    @Serializable @SerialName("kick") data class Kick(val deviceId: String) : Msg
    // ---- track transfer ----
    @Serializable @SerialName("want") data class Want(val trackId: String, val offset: Long, val length: Long) : Msg
    @Serializable @SerialName("nodata") data class NoData(val trackId: String, val reason: String) : Msg
}

val WireJson = Json { classDiscriminator = "t"; ignoreUnknownKeys = true; encodeDefaults = true }
fun Msg.encode(): ByteArray = WireJson.encodeToString(Msg.serializer(), this).encodeToByteArray()
fun decodeMsg(b: ByteArray): Msg = WireJson.decodeFromString(Msg.serializer(), b.decodeToString())
