package dev.eggplayer.navidrome.data

import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class BrowseKey<T : Any>(val resource: String, val arguments: List<Any?> = emptyList())

internal class BrowseCache {
    private val entries = LruCache<BrowseKey<*>, CachedBrowseResult<*>>(96)

    @Synchronized
    fun <T : Any> entry(key: BrowseKey<T>): CachedBrowseResult<T> {
        @Suppress("UNCHECKED_CAST")
        val cached = entries.get(key) as CachedBrowseResult<T>?
        return cached ?: CachedBrowseResult<T>().also { entries.put(key, it) }
    }
}

internal class CachedBrowseResult<T : Any> {
    private val mutex = Mutex()
    private val _value = MutableStateFlow<T?>(null)
    val value = _value.asStateFlow()

    suspend fun update(fetch: suspend (T?) -> T) = mutex.withLock {
        withContext(Dispatchers.Default) {
            // StateFlow retains the previous value when the refreshed content is equal.
            _value.value = fetch(_value.value)
        }
    }
}

internal object BrowseKeys {
    val artists = BrowseKey<List<Artist>>("artists")
    val playlists = BrowseKey<List<Playlist>>("playlists")
    val genres = BrowseKey<List<String>>("genres")
    val favorites = BrowseKey<SearchResults>("favorites")
    val libraryMix = BrowseKey<List<Track>>("library-mix")

    fun shelf(order: String) = BrowseKey<List<Album>>("album-shelf", listOf(order))
    fun album(id: String) = BrowseKey<Collection<Album>>("album", listOf(id))
    fun artist(id: String) = BrowseKey<ArtistPage>("artist", listOf(id))
    fun artistSongs(id: String, albums: List<Album>, limit: Int) =
        BrowseKey<List<Track>>("artist-songs", listOf(id, albums.map { it.id to it.songCount }, limit))
    fun playlist(id: String) = BrowseKey<Collection<Playlist>>("playlist", listOf(id))
    fun song(id: String) = BrowseKey<Track>("song", listOf(id))
    fun search(term: String, limit: Int) = BrowseKey<SearchResults>("search", listOf(term, limit))
    fun lyrics(track: Track) = BrowseKey<Lyrics>("lyrics", listOf(track.id, track.artist, track.title))
}
