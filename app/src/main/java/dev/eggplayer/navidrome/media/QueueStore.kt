package dev.eggplayer.navidrome.media

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.core.content.edit
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import dev.eggplayer.navidrome.InstalledData
import dev.eggplayer.navidrome.data.Server
import dev.eggplayer.navidrome.data.Track
import org.json.JSONArray
import org.json.JSONObject

private const val TRACK = "eggplayer.track"

fun trackMetadata(track: Track, cover: Uri?): MediaMetadata = MediaMetadata.Builder()
    .setTitle(track.title)
    .setArtist(track.artist)
    .setAlbumTitle(track.album)
    .setArtworkUri(cover)
    .setIsBrowsable(false)
    .setIsPlayable(true)
    .setMediaType(if (track.isEpisode) MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE else MediaMetadata.MEDIA_TYPE_MUSIC)
    .setExtras(Bundle().apply { putString(TRACK, track.toJson().toString()) })
    .build()

fun MediaItem.track(): Track? = mediaMetadata.extras?.getString(TRACK)?.let {
    runCatching { Track.from(JSONObject(it)) }.getOrNull()
}

data class SavedQueue(val tracks: List<Track>, val index: Int, val position: Long, val shuffle: Boolean, val repeat: Int)

class QueueStore(context: Context) {
    private val store = context.getSharedPreferences(InstalledData.QUEUES, Context.MODE_PRIVATE)

    fun save(server: Server, queue: SavedQueue) {
        if (queue.tracks.isEmpty()) {
            store.edit { remove(server.key) }
            return
        }
        val data = JSONObject().apply {
            put("tracks", JSONArray().apply { queue.tracks.forEach { put(it.toJson()) } })
            put("index", queue.index)
            put("position", queue.position)
            put("shuffle", queue.shuffle)
            put("repeat", queue.repeat)
        }
        store.edit { putString(server.key, data.toString()) }
    }

    fun restore(server: Server): SavedQueue? = runCatching {
        val raw = store.getString(server.key, null) ?: return@runCatching null
        decodeSavedQueue(JSONObject(raw))
    }.getOrNull()
}

internal fun decodeSavedQueue(data: JSONObject): SavedQueue? {
    val entries = data.optJSONArray("tracks") ?: return null
    if (entries.length() == 0) return null
    val playable = (0 until entries.length()).mapNotNull { index ->
        val item = entries.optJSONObject(index) ?: return@mapNotNull null
        runCatching { Track.from(item) }.getOrNull()?.takeIf(Track::hasAudio)?.let { IndexedValue(index, it) }
    }
    if (playable.isEmpty()) return null
    val originalIndex = data.optInt("index").coerceIn(0, entries.length() - 1)
    val index = playable.indexOfFirst { it.index >= originalIndex }.takeIf { it >= 0 } ?: playable.lastIndex
    val position = if (playable[index].index == originalIndex) data.optLong("position").coerceAtLeast(0L) else 0L
    return SavedQueue(playable.map { it.value }, index, position, data.optBoolean("shuffle"), data.optInt("repeat").coerceIn(0, 2))
}
