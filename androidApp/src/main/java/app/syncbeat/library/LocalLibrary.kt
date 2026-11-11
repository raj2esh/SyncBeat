package app.syncbeat.library

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.LruCache
import app.syncbeat.core.Hex
import app.syncbeat.protocol.TrackInfo
import app.syncbeat.room.TrackSource
import app.syncbeat.security.Sha256
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream

data class LibraryTrack(val info: TrackInfo, val uri: String)

/** Local music the user explicitly picked with the system file picker. Nothing is copied anywhere; only metadata + a content hash is stored. */
class LocalLibrary(private val ctx: Context) {
    private val file = File(ctx.filesDir, "library.json"); private val mutex = Mutex()
    private val _tracks = MutableStateFlow<List<LibraryTrack>>(emptyList()); val tracks: StateFlow<List<LibraryTrack>> = _tracks
    private val art = LruCache<String, Bitmap>(24)
    private val noArt = java.util.Collections.synchronizedSet(HashSet<String>())   // LruCache cannot hold null, so "has no artwork" is remembered here
    init { load() }

    private fun load() {
        if (!file.exists()) return
        try {
            val arr = JSONObject(file.readText()).getJSONArray("items"); val out = ArrayList<LibraryTrack>()
            for (i in 0 until arr.length()) runCatching { val o = arr.getJSONObject(i)
                out += LibraryTrack(TrackInfo(o.getString("id"), o.getString("title"), o.optString("artist"), o.optString("album"), o.getLong("dur"), o.getLong("size"), o.getString("sha"), o.optString("mime", "audio/*")), o.getString("uri")) }
            _tracks.value = out
        } catch (e: Exception) { file.renameTo(File(file.parentFile, "library.json.corrupt")) }
    }
    private fun persist() {
        val arr = JSONArray(); _tracks.value.forEach { t -> arr.put(JSONObject().put("id", t.info.id).put("title", t.info.title).put("artist", t.info.artist).put("album", t.info.album).put("dur", t.info.durationMs).put("size", t.info.sizeBytes).put("sha", t.info.sha256).put("mime", t.info.mime).put("uri", t.uri)) }
        val tmp = File(file.parentFile, "library.json.tmp"); tmp.writeText(JSONObject().put("version", 1).put("items", arr).toString()); tmp.renameTo(file)
    }

    /** Returns how many tracks were added (duplicates by content hash are skipped). */
    suspend fun import(uris: List<Uri>, progress: (Int, Int) -> Unit = { _, _ -> }): Int = withContext(Dispatchers.IO) {
        var added = 0
        for ((i, uri) in uris.withIndex()) {
            progress(i, uris.size)
            try {
                try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                val track = describe(uri) ?: continue
                mutex.withLock { if (_tracks.value.none { it.info.id == track.info.id }) { _tracks.value = _tracks.value + track; persist(); added++ } }
            } catch (e: Exception) { /* unreadable file: skip */ }
        }
        progress(uris.size, uris.size); added
    }

    private fun describe(uri: Uri): LibraryTrack? {
        var name = (uri.lastPathSegment ?: "Track").substringAfterLast('/').replace('_', ' '); var size = -1L
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c -> if (c.moveToFirst()) { c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = c.getString(it) ?: name }; c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { size = c.getLong(it) } } }
        val sha = Sha256.Stream(); var total = 0L
        ctx.contentResolver.openInputStream(uri)?.use { s -> val buf = ByteArray(64 * 1024); while (true) { val n = s.read(buf); if (n <= 0) break; sha.update(buf, 0, n); total += n } } ?: return null
        val mmr = MediaMetadataRetriever(); var title = name.substringBeforeLast('.'); var artist = ""; var album = ""; var dur = 0L
        try { mmr.setDataSource(ctx, uri)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }?.let { title = it }
            artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: ""; album = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: ""
            dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0 } catch (_: Exception) {} finally { try { mmr.release() } catch (_: Exception) {} }
        if (dur <= 0) return null    // not decodable audio
        val hash = Hex.encode(sha.digest())
        return LibraryTrack(TrackInfo(hash.take(16), title, artist, album, dur, total, hash, ctx.contentResolver.getType(uri) ?: "audio/*"), uri.toString())
    }

    fun remove(id: String) { _tracks.value = _tracks.value.filter { it.info.id != id }; persist() }
    fun find(id: String): LibraryTrack? = _tracks.value.firstOrNull { it.info.id == id }
    fun artwork(t: LibraryTrack): Bitmap? {
        art.get(t.info.id)?.let { return it }
        if (t.info.id in noArt) return null
        val mmr = MediaMetadataRetriever(); val bmp = try { mmr.setDataSource(ctx, Uri.parse(t.uri)); mmr.embeddedPicture?.let { BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply { inSampleSize = 2 }) } } catch (e: Exception) { null } finally { try { mmr.release() } catch (_: Exception) {} }
        if (bmp != null) art.put(t.info.id, bmp) else noArt.add(t.info.id)
        return bmp
    }
}

class ContentTrackSource(private val ctx: Context, override val info: TrackInfo, private val uri: Uri) : TrackSource {
    private val pfd by lazy { ctx.contentResolver.openFileDescriptor(uri, "r")!! }
    private val ch by lazy { FileInputStream(pfd.fileDescriptor).channel }
    override suspend fun read(offset: Long, length: Int): ByteArray = withContext(Dispatchers.IO) {
        synchronized(this@ContentTrackSource) { val bb = java.nio.ByteBuffer.allocate(length); var p = offset; while (bb.hasRemaining()) { val n = ch.read(bb, p); if (n <= 0) break; p += n }; bb.array().copyOf(bb.position()) }
    }
}
