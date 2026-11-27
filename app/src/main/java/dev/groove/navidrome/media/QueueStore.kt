package dev.groove.navidrome.media

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import dev.groove.navidrome.data.Server
import dev.groove.navidrome.data.Track
import dev.groove.navidrome.data.objects
import org.json.JSONArray
import org.json.JSONObject

private const val TRACK = "groove.track"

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
    private val store = context.getSharedPreferences("groove_queues", Context.MODE_PRIVATE)

    fun save(server: Server, queue: SavedQueue) {
        if (queue.tracks.isEmpty()) {
            store.edit().remove(server.key).apply()
            return
        }
        val data = JSONObject().apply {
            put("tracks", JSONArray().apply { queue.tracks.forEach { put(it.toJson()) } })
            put("index", queue.index)
            put("position", queue.position)
            put("shuffle", queue.shuffle)
            put("repeat", queue.repeat)
        }
        store.edit().putString(server.key, data.toString()).apply()
    }

    fun restore(server: Server): SavedQueue? = runCatching {
        val raw = store.getString(server.key, null) ?: return@runCatching null
        val data = JSONObject(raw)
        val tracks = data.optJSONArray("tracks").objects(Track::from)
        if (tracks.isEmpty()) return@runCatching null
        SavedQueue(tracks, data.optInt("index").coerceIn(tracks.indices), data.optLong("position").coerceAtLeast(0),
            data.optBoolean("shuffle"), data.optInt("repeat").coerceIn(0, 2))
    }.getOrNull()
}
