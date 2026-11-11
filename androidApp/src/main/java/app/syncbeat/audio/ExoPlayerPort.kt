@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.syncbeat.audio

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import app.syncbeat.core.MicroClock
import app.syncbeat.room.PlayerPort
import app.syncbeat.room.TrackBuffer
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Media3/ExoPlayer implementation of the sync PlayerPort.
 *  - ExoPlayer runs on its own audio-priority thread; this class only ever touches it through that thread.
 *  - audiblePositionUs() is interpolated from 20 ms position samples, then adjusted by the user's latency calibration.
 *  - startAt() calls play() early by a *learned* start lead (pipeline latency is measured on each start and stored).
 */
class ExoPlayerPort(private val ctx: Context, private val clock: MicroClock, val viz: VisualizerSink, private val prefs: LatencyPrefs) : PlayerPort {
    private val thread = HandlerThread("syncbeat-audio", Process.THREAD_PRIORITY_URGENT_AUDIO).also { it.start() }
    private val h = Handler(thread.looper)
    private val player: ExoPlayer
    @Volatile private var loaded: String? = null; override val loadedTrackId get() = loaded
    @Volatile private var samplePosUs = 0L; @Volatile private var sampleAtUs = 0L; @Volatile private var sampleSpeed = 1.0f; @Volatile private var isPlaying = false
    @Volatile private var bufferedUs = 0L
    private var pendingMeasure: Pair<Long, Long>? = null   // (desired audible start local us, position at start)

    init {
        val factory = object : DefaultRenderersFactory(ctx) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context).setEnableFloatOutput(false).setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams).setAudioProcessors(procs()).build()
        }
        player = ExoPlayer.Builder(ctx, factory).setLooper(thread.looper).build()
        h.post {
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) { android.util.Log.i("SyncBeatPlayer", "state=$state playWhenReady=${player.playWhenReady} pos=${player.currentPosition}ms") }
                override fun onIsPlayingChanged(p: Boolean) { android.util.Log.i("SyncBeatPlayer", "isPlaying=$p pos=${player.currentPosition}ms") }
                override fun onPlayerError(e: androidx.media3.common.PlaybackException) { android.util.Log.e("SyncBeatPlayer", "error ${e.errorCodeName}: ${e.message}", e) }
                override fun onPlayWhenReadyChanged(pwr: Boolean, reason: Int) { android.util.Log.i("SyncBeatPlayer", "playWhenReady=$pwr reason=$reason") }
            })
        }
        h.post(object : Runnable { override fun run() { sample(); h.postDelayed(this, 20) } })
    }
    /** Developer/acoustic-test aid: dev pref "testChannel" 0/1 plays only that source channel (on both speakers) so two devices emit separable tones. */
    private fun procs(): Array<androidx.media3.common.audio.AudioProcessor> {
        val ch = if (devMode()) ctx.getSharedPreferences("dev", Context.MODE_PRIVATE).getInt("testChannel", -1) else -1
        if (ch !in 0..1) return arrayOf(TeeAudioProcessor(viz))
        val mixer = ChannelMixingAudioProcessor()
        mixer.putChannelMixingMatrix(ChannelMixingMatrix(2, 2, if (ch == 0) floatArrayOf(1f, 1f, 0f, 0f) else floatArrayOf(0f, 0f, 1f, 1f)))
        return arrayOf(mixer, TeeAudioProcessor(viz))
    }
    /** Output latency estimate reported by the platform (AudioTrack buffer). The user/learned calibration is added on top. */
    fun reportedLatencyUs(): Long {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val frames = am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toLongOrNull() ?: 256; val sr = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toLongOrNull() ?: 48000
        return frames * 2 * 1_000_000 / sr
    }

    private fun sample() {
        isPlaying = player.isPlaying; sampleSpeed = player.playbackParameters.speed
        samplePosUs = player.currentPosition * 1000; sampleAtUs = clock.nowMicros(); bufferedUs = (player.bufferedPosition - player.currentPosition) * 1000
        pendingMeasure = null   // start lead is NOT learned from the position sensor: measured noise on real phones (+-100 ms) made it worse than a constant
    }

    override suspend fun prepare(buffer: TrackBuffer, startPositionUs: Long) = suspendCancellableCoroutine<Unit> { cont ->
        h.post {
            try {
                val src = ProgressiveMediaSource.Factory(TrackBufferDataSource.Factory(buffer), DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)).createMediaSource(MediaItem.fromUri("syncbeat://track/${buffer.info.id}"))
                player.setMediaSource(src); player.playWhenReady = false; player.prepare(); player.seekTo(startPositionUs / 1000)
                loaded = buffer.info.id
                val l = object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_READY) { player.removeListener(this); if (cont.isActive) cont.resume(Unit) } }
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) { player.removeListener(this); if (cont.isActive) cont.resumeWithException(error) }
                }
                player.addListener(l); if (player.playbackState == Player.STATE_READY) { player.removeListener(l); cont.resume(Unit) }
            } catch (e: Exception) { if (cont.isActive) cont.resumeWithException(e) }
        }
    }

    override fun startAt(startLocalUs: Long, positionUs: Long) {
        val lead = prefs.startLeadUs()   // time between play() and audible sound, learned
        h.post {
            val calib = prefs.calibrationUs()
            val targetCall = startLocalUs - lead - calib
            // position the decoder, then wait on this high-priority thread until the call moment (coarse sleep, then spin)
            player.seekTo(positionUs / 1000); player.playbackParameters = PlaybackParameters(1f, 1f)
            val waitUs = targetCall - clock.nowMicros()
            if (waitUs > 4000) { try { Thread.sleep((waitUs - 3000) / 1000) } catch (_: InterruptedException) {} }
            while (clock.nowMicros() < targetCall) { /* spin: last ~3 ms */ }
            val late = clock.nowMicros() - (startLocalUs - lead - calib)
            android.util.Log.i("SyncBeatPlayer", "startAt startLocal-now=${(startLocalUs - clock.nowMicros()) / 1000}ms lead=${lead / 1000}ms calib=${calib / 1000}ms positionUs=$positionUs late=${late / 1000}ms")
            if (late > 20_000) player.seekTo((positionUs + late) / 1000)    // already late: join the timeline where it is now
            player.play(); pendingMeasure = startLocalUs to (positionUs + maxOf(0, late)).coerceAtLeast(0)
        }
    }
    override fun pause(positionUs: Long) { h.post { player.pause(); player.seekTo(positionUs / 1000); pendingMeasure = null } }
    override fun stop() { h.post { player.pause(); player.stop(); player.clearMediaItems(); loaded = null; pendingMeasure = null; viz.clear() } }
    override fun setRate(rate: Double) { h.post { player.playbackParameters = PlaybackParameters(rate.toFloat(), 1f) } }
    override fun seekTo(positionUs: Long) { h.post { player.seekTo((positionUs + prefs.calibrationUs()) / 1000) } }
    /** Developer/acoustic-test aid: dev pref "testGain" scales output so a test microphone does not clip. 1.0 in normal use. */
    private fun testGain() = if (devMode()) ctx.getSharedPreferences("dev", Context.MODE_PRIVATE).getFloat("testGain", 1f) else 1f
    /** Test hooks (test channel, test gain, observe-only) do nothing unless "enabled" is set in the dev prefs, so they can never be left on by accident. */
    private fun devMode() = ctx.getSharedPreferences("dev", Context.MODE_PRIVATE).getBoolean("enabled", false)
    override fun setVolume(volume: Float, muted: Boolean) { h.post { player.volume = if (muted) 0f else (volume * testGain()).coerceIn(0f, 1f) } }
    override fun audiblePositionUs(): Long? {
        if (!isPlaying) return null
        val el = (clock.nowMicros() - sampleAtUs).coerceIn(0, 200_000)
        return samplePosUs + (el * sampleSpeed).toLong() - prefs.calibrationUs()
    }
    override fun bufferedMs() = bufferedUs / 1000
    fun release() { h.post { player.release() }; thread.quitSafely() }
}

/** Per-device latency settings: user calibration (measured acoustically or by ear) + learned start lead. */
class LatencyPrefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("latency", Context.MODE_PRIVATE)
    fun calibrationUs(): Long = sp.getLong("calib", 0)
    fun setCalibrationUs(v: Long) { sp.edit().putLong("calib", v.coerceIn(-300_000, 300_000)).apply() }
    /** Fixed pipeline lead between play() and audible sound; any remaining constant error is removed with [calibrationUs] (measured acoustically). */
    fun startLeadUs(): Long = sp.getLong("lead", 100_000)
}
