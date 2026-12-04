package dev.eggplayer.navidrome.data

import dev.eggplayer.navidrome.InstalledData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.time.Instant
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ServerException(message: String, val httpStatus: Int? = null, val code: Int? = null) : IOException(message)

class Subsonic internal constructor(
    val server: Server, private val http: OkHttpClient,
    private val catalog: OfflineCatalog? = null, private val network: NetworkStatus? = null,
) {
    private val mutations by lazy { http.newBuilder().retryOnConnectionFailure(false).build() }

    suspend fun ping() { call("ping") }

    suspend fun albums(type: String, size: Int = 20, offset: Int = 0,
        genre: String? = null, libraryId: String? = null): List<Album> {
        val parameters = mutableListOf("type" to type, "size" to size.toString(), "offset" to offset.toString())
        genre?.let { parameters.add("genre" to it) }
        libraryId?.let { parameters.add("musicFolderId" to it) }
        return call("getAlbumList2", parameters).optJSONObject("albumList2")
            ?.optJSONArray("album").objects(Album::from)
    }

    suspend fun album(id: String): Collection<Album> {
        val value = call("getAlbum", listOf("id" to id)).getJSONObject("album")
        return Collection(Album.from(value), value.optJSONArray("song").objects(Track::from))
    }

    suspend fun artists(): List<Artist> = call("getArtists").optJSONObject("artists")
        ?.optJSONArray("index").objects { it.optJSONArray("artist").objects(Artist::from) }.flatten()

    suspend fun artist(id: String): ArtistPage {
        val value = call("getArtist", listOf("id" to id)).getJSONObject("artist")
        return ArtistPage(Artist.from(value), value.optJSONArray("album").objects(Album::from))
    }

    suspend fun artistMusicBrainzId(id: String): String? =
        call("getArtistInfo2", listOf("id" to id, "count" to "0")).optJSONObject("artistInfo2")?.text("musicBrainzId")

    suspend fun song(id: String): Track = Track.from(call("getSong", listOf("id" to id)).getJSONObject("song"))

    suspend fun genres(): List<String> = call("getGenres").optJSONObject("genres")
        ?.optJSONArray("genre").objects { it.optString("value") }.filter(String::isNotBlank).sorted()

    suspend fun musicFolders(): List<Pair<String, String>> = call("getMusicFolders").optJSONObject("musicFolders")
        ?.optJSONArray("musicFolder").objects { it.optString("id") to it.optString("name") }
        .filter { (id, name) -> id.isNotBlank() && name.isNotBlank() }

    suspend fun randomSongs(genre: String? = null): List<Track> {
        val parameters = listOf("size" to "30") + listOfNotNull(genre?.let { "genre" to it })
        return call("getRandomSongs", parameters).optJSONObject("randomSongs")
            ?.optJSONArray("song").objects(Track::from)
    }

    internal suspend fun libraryMix(cached: List<Track>?): List<Track> =
        cached?.takeIf { it.isNotEmpty() } ?: randomSongs()

    internal suspend fun artistSongs(albums: List<Album>, limit: Int = Int.MAX_VALUE): List<Track> {
        val songs = LinkedHashMap<String, Track>()
        for (batch in albums.chunked(4)) {
            val collections = coroutineScope {
                batch.map { release -> async {
                    val cached = server.browseCache.entry(BrowseKeys.album(release.id))
                    cached.update { previous ->
                        previous?.takeIf {
                            network?.connected?.value != false && server.reachable.value &&
                                (release.songCount == null || it.tracks.size == release.songCount)
                        }
                            ?: album(release.id)
                    }
                    checkNotNull(cached.value.value)
                } }.awaitAll()
            }
            for (song in collections.flatMap { it.tracks }) {
                if (song.hasAudio) songs.putIfAbsent(song.id, song)
                if (songs.size >= limit) return songs.values.toList()
            }
        }
        return songs.values.toList()
    }

    suspend fun radio(seed: Track, excluded: Set<String>): List<Track> {
        fun List<Track>.available() = distinctBy(Track::id).filter { it.id !in excluded && it.id != seed.id }

        val similar = optionalRecommendation("getSonicSimilarTracks", seed.id)
            ?.optJSONArray("sonicMatch")
            .objects { match -> match.optJSONObject("entry")?.let(Track::from) }
            .filterNotNull().available()
        if (similar.isNotEmpty()) return similar

        val related = seed.artistId?.let { optionalRecommendation("getSimilarSongs2", it) }
            ?.optJSONObject("similarSongs2")?.optJSONArray("song").objects(Track::from).available()
        if (related.isNotEmpty()) return related

        val genre = seed.genre ?: seed.albumId?.let {
            try { album(it).tracks.firstNotNullOfOrNull(Track::genre) } catch (_: ServerException) { null }
        }
        if (genre != null) {
            val fromGenre = randomSongs(genre).available()
            if (fromGenre.isNotEmpty()) return fromGenre
        }
        return randomSongs().available()
    }

    private suspend fun optionalRecommendation(endpoint: String, id: String): JSONObject? =
        try {
            call(endpoint, listOf("id" to id, "count" to "25"))
        } catch (_: ServerException) {
            null
        }

    suspend fun catalogTracks(offset: Int, size: Int): List<Track> =
        call("search3", listOf("query" to "", "artistCount" to "0", "albumCount" to "0",
            "songCount" to size.toString(), "songOffset" to offset.toString()))
            .optJSONObject("searchResult3")?.optJSONArray("song").objects(Track::from)

    suspend fun rate(id: String, rating: Int) {
        require(rating in 0..5)
        call("setRating", listOf("id" to id, "rating" to rating.toString()), write = true)
    }

    suspend fun search(query: String, limit: Int = 24, offset: Int = 0): SearchResults {
        val value = call("search3", listOf(
            "query" to query,
            "artistCount" to limit.toString(), "artistOffset" to offset.toString(),
            "albumCount" to limit.toString(), "albumOffset" to offset.toString(),
            "songCount" to limit.toString(), "songOffset" to offset.toString(),
        )).optJSONObject("searchResult3")
        return SearchResults(
            value?.optJSONArray("song").objects(Track::from),
            value?.optJSONArray("album").objects(Album::from),
            value?.optJSONArray("artist").objects(Artist::from),
        )
    }

    suspend fun tracksForVoiceSearch(query: String): List<Track> {
        if (query.isBlank()) return randomSongs()
        val matches = search(query)
        return matches.tracks.ifEmpty {
            matches.albums.firstOrNull()?.let { album(it.id).tracks }
                ?: matches.artists.firstOrNull()?.let { artist(it.id).albums.firstOrNull() }
                    ?.let { album(it.id).tracks }.orEmpty()
        }
    }

    suspend fun favorites(): SearchResults {
        val value = call("getStarred2").optJSONObject("starred2")
        return SearchResults(
            value?.optJSONArray("song").objects(Track::from),
            value?.optJSONArray("album").objects(Album::from),
            value?.optJSONArray("artist").objects(Artist::from),
        )
    }

    suspend fun star(key: String, id: String, starred: Boolean) {
        call(if (starred) "star" else "unstar", listOf(key to id), write = true)
    }

    suspend fun playlists(): List<Playlist> = call("getPlaylists").optJSONObject("playlists")
        ?.optJSONArray("playlist").objects(Playlist::from)

    suspend fun playlist(id: String): Collection<Playlist> {
        val value = call("getPlaylist", listOf("id" to id)).getJSONObject("playlist")
        return Collection(Playlist.from(value), value.optJSONArray("entry").objects(Track::from))
    }

    suspend fun createPlaylist(name: String, tracks: List<String>) {
        call("createPlaylist", listOf("name" to name) + tracks.map { "songId" to it }, write = true)
    }

    suspend fun renamePlaylist(playlist: String, name: String) {
        call("updatePlaylist", listOf("playlistId" to playlist, "name" to name), write = true)
    }

    suspend fun addToPlaylist(playlist: String, tracks: List<String>) {
        call("updatePlaylist", listOf("playlistId" to playlist) + tracks.map { "songIdToAdd" to it }, write = true)
    }

    suspend fun removeFromPlaylist(playlist: String, index: Int) {
        call("updatePlaylist", listOf("playlistId" to playlist, "songIndexToRemove" to index.toString()), write = true)
    }

    suspend fun deletePlaylist(playlist: String) {
        call("deletePlaylist", listOf("id" to playlist), write = true)
    }

    suspend fun scrobble(id: String, time: Long, submission: Boolean) {
        call("scrobble", listOf("id" to id, "time" to time.toString(), "submission" to submission.toString()), write = true)
    }

    internal suspend fun playQueue(): RemotePlayQueue {
        val indexed = server.queueByIndex
        val value = if (indexed) {
            try {
                call("getPlayQueueByIndex").optJSONObject("playQueueByIndex")
            } catch (error: ServerException) {
                if (error.httpStatus !in listOf(404, 501) && error.code !in listOf(20, 30)) throw error
                null
            }
        } else null
        if (indexed && value == null) server.queueByIndex = false
        val queue = value ?: call("getPlayQueue").optJSONObject("playQueue") ?: JSONObject()
        val tracks = queue.optJSONArray("entry").objects(Track::from)
        val index = if (value == null) tracks.indexOfFirst { it.id == queue.text("current") }
        else queue.optInt("currentIndex")
        return RemotePlayQueue(tracks, index.coerceIn(0, (tracks.size - 1).coerceAtLeast(0)),
            queue.optLong("position").coerceAtLeast(0L), queue.changedAt(), queue.text("changedBy"))
    }

    internal suspend fun savePlayQueue(ids: List<String>, index: Int, position: Long, client: String) {
        val common = ids.map { "id" to it } + ("position" to position.toString())
        if (server.queueByIndex) {
            call("savePlayQueueByIndex", common + ("currentIndex" to index.toString()), write = true, client = client)
        } else {
            val current = ids.getOrNull(index)?.let { listOf("current" to it) }.orEmpty()
            call("savePlayQueue", common + current, write = true, client = client)
        }
    }

    internal suspend fun bookmarks(): List<RemoteBookmark> =
        call("getBookmarks").optJSONObject("bookmarks")?.optJSONArray("bookmark").objects { bookmark ->
            bookmark.optJSONObject("entry")?.text("id")?.let { id ->
                val comment = bookmark.text("comment")
                val position = if (comment.hasPlayedMarker()) -1L
                else bookmark.optLong("position").coerceAtLeast(0L)
                RemoteBookmark(id, position, bookmark.changedAt(), comment)
            }
        }.filterNotNull()

    internal suspend fun saveBookmark(id: String, position: Long, duration: Long, previousComment: String?) {
        val location = if (position == -1L) duration.coerceAtLeast(0L) else position
        val note = if (previousComment.hasPlayedMarker()) {
            previousComment.orEmpty().substringBeforeLast('\n', "").removeSuffix("\r")
        } else previousComment.orEmpty()
        val comment = if (position == -1L) listOf(note, PLAYED_BOOKMARK).filter(String::isNotEmpty).joinToString("\n")
        else note
        val parameters = listOf("id" to id, "position" to location.toString(), "comment" to comment)
        call("createBookmark", parameters, write = true)
    }

    suspend fun lyrics(track: Track): Lyrics {
        val structured = try {
            call("getLyricsBySongId", listOf("id" to track.id)).optJSONObject("lyricsList")
                ?.optJSONArray("structuredLyrics").objects { entry ->
                    val synced = entry.optBoolean("synced")
                    val offset = entry.optLong("offset").coerceIn(-60_000, 60_000)
                    Lyrics(entry.optJSONArray("line").objects { line ->
                        val start = line.optLong("start", -1).takeIf { synced && it >= 0 }
                        LyricLine(line.optString("value"), start?.let { (it - offset).coerceAtLeast(0) })
                    }, synced)
                }.filter { lyrics -> lyrics.lines.any { it.text.isNotBlank() } }
        } catch (_: ServerException) {
            emptyList()
        }
        structured.firstOrNull { it.synced && it.lines.any { line -> line.startMs != null } }?.let { lyrics ->
            return lyrics.copy(lines = lyrics.lines.sortedBy { it.startMs ?: Long.MAX_VALUE })
        }
        (structured.firstOrNull { !it.synced } ?: structured.firstOrNull())?.let { return it.copy(synced = false) }
        val plain = try {
            call("getLyrics", listOf("artist" to track.artist, "title" to track.title))
                .optJSONObject("lyrics")?.text("value")
        } catch (error: ServerException) {
            if (error.code !in listOf(20, 30, 70) && error.httpStatus !in listOf(404, 501)) throw error
            null
        }
        return parseLyrics(plain.orEmpty())
    }

    internal suspend fun call(
        endpoint: String,
        parameters: List<Pair<String, String>> = emptyList(),
        write: Boolean = false,
        client: String = CLIENT_NAME,
    ): JSONObject {
        val connected = network?.connected?.value != false
        if (!write && catalog != null && (!connected || !server.reachable.value)) {
            catalog.response(server, endpoint, parameters)?.let { return it }
        }
        if (!connected) throw ServerException(
            if (write || endpoint == "ping") "You’re offline."
            else "This page isn’t saved yet. Connect to sync your library.",
        )
        val request = if (write) {
            val form = FormBody.Builder().apply { parameters.forEach { (key, value) -> add(key, value) } }.build()
            Request.Builder().url(endpoint(server, endpoint, client = client)).post(form).build()
        } else {
            Request.Builder().url(endpoint(server, endpoint, parameters, client)).build()
        }
        val raw = try {
            (if (write) mutations else http).newCall(request).read()
        } catch (error: IOException) {
            if (catalog != null && (error !is ServerException || (error.httpStatus ?: 0) >= 500)) {
                server.reachable.value = false
                if (!write) catalog.response(server, endpoint, parameters)?.let { return it }
            }
            throw error
        }
        if (catalog != null) server.reachable.value = true
        val response = withContext(Dispatchers.Default) {
            val response = try {
                JSONObject(raw).getJSONObject("subsonic-response")
            } catch (_: org.json.JSONException) {
                throw ServerException("This address did not return a Subsonic response.")
            }
            if (response.optString("status") != "ok") {
                val error = response.optJSONObject("error")
                throw ServerException(error?.text("message") ?: "The server could not complete this request.",
                    code = error?.optInt("code"))
            }
            response
        }
        if (!write) catalog?.remember(server, endpoint, parameters, response)
        return response
    }

    companion object {
        private val random = SecureRandom()

        internal fun endpoint(
            server: Server, method: String, parameters: List<Pair<String, String>> = emptyList(), client: String = CLIENT_NAME,
        ): HttpUrl {
            val salt = ByteArray(12).also(random::nextBytes).toHexString()
            return server.url.newBuilder().addPathSegments("rest/$method.view")
                .addQueryParameter("u", server.user)
                .addQueryParameter("t", digest("MD5", server.password + salt))
                .addQueryParameter("s", salt)
                .addQueryParameter("v", "1.16.1")
                .addQueryParameter("c", client)
                .addQueryParameter("f", "json")
                .apply { parameters.forEach { (key, value) -> addQueryParameter(key, value) } }
                .build()
        }
    }
}

object MediaAddress {
    const val HOST = InstalledData.MEDIA_HOST

    fun url(server: Server, kind: String, id: String, size: Int = 0): HttpUrl =
        "https://$HOST/".toHttpUrl().newBuilder().addPathSegment(server.key).addPathSegment(kind)
            .addPathSegment(id).addPathSegment(size.toString()).build()

    fun resolve(url: HttpUrl, server: Server?): HttpUrl {
        val parts = url.pathSegments
        if (server == null || parts.size != 4 || parts[0] != server.key) {
            throw IOException("Connect to the server for this music.")
        }
        val (_, kind, id, size) = parts
        return when (kind) {
            "stream" -> Subsonic.endpoint(server, "stream", buildList {
                add("id" to id)
                if (size == "0") add("format" to "raw") else {
                    add("format" to "mp3")
                    add("maxBitRate" to size)
                }
            })
            "download" -> Subsonic.endpoint(server, "download", listOf("id" to id))
            "cover" -> Subsonic.endpoint(server, "getCoverArt", listOf("id" to id, "size" to size))
            else -> throw IOException("Unsupported media request.")
        }
    }
}

fun Throwable.userMessage(): String = when (this) {
    is ServerException, is IllegalArgumentException -> message ?: "Check your settings and try again."
    is java.net.UnknownHostException -> "Server address could not be found."
    is javax.net.ssl.SSLException -> "Could not verify the server’s HTTPS connection."
    is IOException -> "Could not reach the server. Check your connection and try again."
    else -> "Something went wrong. Please try again."
}

private suspend fun Call.read(): String = readResponse { response ->
    response.body?.string() ?: throw ServerException("The server returned an empty response.")
}

internal suspend fun <T> Call.readResponse(
    httpError: ((Response) -> Exception)? = null, read: (Response) -> T,
): T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            try {
                val value = response.use {
                    if (!it.isSuccessful) throw (httpError?.invoke(it)
                        ?: ServerException("The server returned HTTP ${it.code}.", httpStatus = it.code))
                    read(it)
                }
                continuation.resume(value)
            } catch (error: Exception) {
                continuation.resumeWithException(error)
            }
        }
    })
}

internal const val CLIENT_NAME = "Egg Player"
private const val PLAYED_BOOKMARK = "Played in Egg Player"

private fun String?.hasPlayedMarker(): Boolean {
    val marker = this?.lineSequence()?.lastOrNull()
    return marker == PLAYED_BOOKMARK || marker == InstalledData.OLD_PLAYED_BOOKMARK
}

private fun JSONObject.changedAt(): Long =
    text("changed")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L
