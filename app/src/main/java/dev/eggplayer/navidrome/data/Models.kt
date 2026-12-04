package dev.eggplayer.navidrome.data

import org.json.JSONArray
import org.json.JSONObject

data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: String?,
    val artistId: String?,
    val cover: String?,
    val duration: Int,
    val starred: Boolean = false,
    val genre: String? = null,
    val playCount: Long? = null,
    val played: String? = null,
    val rating: Int? = null,
    val format: AudioFormat = AudioFormat(),
    val episodeUrl: String? = null,
    val isEpisode: Boolean = false,
    val legacyYouTubeVideoId: String? = null,
    val youtubeReference: String? = null,
    val youtubeAudioId: String? = null,
    val episodePublishedAt: Long = 0L,
) {
    val hasAudio get() = onNavidrome || episodeUrl != null || youtubeAudioId != null
    val onNavidrome get() = episodeUrl == null && legacyYouTubeVideoId == null && youtubeAudioId == null
    val canDownload get() = hasAudio && youtubeAudioId == null

    fun toJson() = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("artist", artist)
        put("album", album)
        put("albumId", albumId)
        put("artistId", artistId)
        put("coverArt", cover)
        put("duration", duration)
        if (starred) put("starred", true)
        put("genre", genre)
        put("playCount", playCount)
        put("played", played)
        put("userRating", rating)
        put("suffix", format.codec)
        put("bitRate", format.bitrate)
        put("bitDepth", format.bitDepth)
        put("samplingRate", format.sampleRate)
        put("channelCount", format.channels)
        put("episodeUrl", episodeUrl)
        if (isEpisode) put("episode", true)
        put("youtubeVideoId", legacyYouTubeVideoId)
        put("youtubeReference", youtubeReference)
        put("youtubeAudioId", youtubeAudioId)
        if (episodePublishedAt != 0L) put("episodePublishedAt", episodePublishedAt)
    }

    companion object {
        fun from(value: JSONObject) = Track(
            id = value.getString("id"),
            title = value.optString("title", "Untitled track"),
            artist = value.optString("artist", "Unknown artist"),
            album = value.optString("album"),
            albumId = value.text("albumId"),
            artistId = value.text("artistId"),
            cover = value.text("coverArt")?.takeUnless { value.text("youtubeVideoId") != null && isYouTubeThumbnail(it) },
            duration = value.optInt("duration").coerceAtLeast(0),
            starred = value.text("starred") != null,
            genre = value.text("genre"),
            playCount = value.optLong("playCount", -1L).takeIf { it >= 0L },
            played = value.text("played"),
            rating = value.optInt("userRating", -1).takeIf { it in 0..5 },
            format = AudioFormat(
                value.text("suffix") ?: value.text("contentType")?.substringAfter('/'),
                value.optInt("bitRate").takeIf { it > 0 },
                value.optInt("bitDepth").takeIf { it > 0 },
                value.optInt("samplingRate").takeIf { it > 0 },
                value.optInt("channelCount").takeIf { it > 0 },
            ),
            episodeUrl = value.text("episodeUrl"),
            isEpisode = value.optBoolean("episode") || value.text("episodeUrl") != null || value.text("youtubeAudioId") != null ||
                value.text("youtubeVideoId")?.let(::validYouTubeVideoId) == true ||
                value.text("genre")?.let(::isPodcastLabel) == true,
            legacyYouTubeVideoId = value.text("youtubeVideoId")?.takeIf(::validYouTubeVideoId),
            youtubeReference = value.text("youtubeReference")?.takeIf(::validYouTubeVideoId),
            youtubeAudioId = value.text("youtubeAudioId")?.takeIf(::validYouTubeVideoId),
            episodePublishedAt = value.optLong("episodePublishedAt"),
        )
    }
}

data class AudioFormat(
    val codec: String? = null,
    val bitrate: Int? = null,
    val bitDepth: Int? = null,
    val sampleRate: Int? = null,
    val channels: Int? = null,
)

data class Album(
    val id: String, val title: String, val artist: String, val cover: String?, val year: Int, val starred: Boolean,
    val playCount: Long? = null, val played: String? = null,
    val songCount: Int? = null, val genre: String? = null, val isSingle: Boolean = false,
) {
    companion object {
        fun from(value: JSONObject) = Album(
            value.getString("id"),
            value.text("name") ?: value.optString("title", "Untitled album"),
            value.optString("artist", "Unknown artist"),
            value.text("coverArt"),
            value.optInt("year"),
            value.text("starred") != null,
            value.optLong("playCount", -1L).takeIf { it >= 0L },
            value.text("played"),
            songCount = value.optInt("songCount", -1).takeIf { it >= 0 },
            genre = value.text("genre") ?: value.optJSONArray("genres")?.optJSONObject(0)?.text("name"),
            isSingle = value.optJSONArray("releaseTypes")?.let { types ->
                (0 until types.length()).any { types.optString(it).equals("single", ignoreCase = true) }
            } ?: false,
        )
    }
}

data class Artist(val id: String, val name: String, val cover: String?, val starred: Boolean,
    val musicBrainzId: String? = null) {
    companion object {
        fun from(value: JSONObject) = Artist(
            value.getString("id"), value.optString("name", "Unknown artist"),
            value.text("coverArt"), value.text("starred") != null,
            value.text("musicBrainzId") ?: value.text("musicBrainzID"),
        )
    }
}

data class Playlist(val id: String, val name: String, val cover: String?, val count: Int, val owner: String?) {
    companion object {
        fun from(value: JSONObject) = Playlist(
            value.getString("id"), value.optString("name", "Untitled playlist"),
            value.text("coverArt"), value.optInt("songCount"), value.text("owner"),
        )
    }
}

data class SearchResults(
    val tracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
) {
    val isEmpty get() = tracks.isEmpty() && albums.isEmpty() && artists.isEmpty()
}
data class Collection<T>(val item: T, val tracks: List<Track>)
data class ArtistPage(val artist: Artist, val albums: List<Album>)
data class LyricLine(val text: String, val startMs: Long?)
data class Lyrics(val lines: List<LyricLine>, val synced: Boolean, val estimated: Boolean = false)

internal fun JSONObject.text(key: String): String? =
    optString(key).takeIf { !isNull(key) && it.isNotBlank() }

internal fun <T> JSONArray?.objects(transform: (JSONObject) -> T): List<T> = buildList {
    if (this@objects == null) return@buildList
    for (index in 0 until this@objects.length()) {
        this@objects.optJSONObject(index)?.let { add(transform(it)) }
    }
}
