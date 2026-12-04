package dev.eggplayer.navidrome.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.eggplayer.navidrome.data.Album
import dev.eggplayer.navidrome.data.BrowseKey
import dev.eggplayer.navidrome.data.Subsonic
import dev.eggplayer.navidrome.data.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val PAGE_SIZE = 48
private const val MAX_REFRESH_SIZE = 500

internal data class AlbumPage(val albums: List<Album>, val hasMore: Boolean)

internal data class AlbumPages(
    val albums: List<Album> = emptyList(),
    val nextOffset: Int = 0,
    val hasMore: Boolean = true,
) {
    suspend fun append(fetch: suspend (Int, Int) -> AlbumPage): AlbumPages {
        val page = fetch(nextOffset, PAGE_SIZE)
        val combined = (albums + page.albums).distinctBy(Album::id)
        return AlbumPages(combined, nextOffset + PAGE_SIZE, page.hasMore)
    }
}

internal data class AlbumPaging(
    val albums: List<Album>,
    val loading: Boolean,
    val hasMore: Boolean,
    val error: String?,
    val loadMore: () -> Unit,
    val retry: () -> Unit,
)

@Composable
internal fun loadCatalogAlbums(api: Subsonic, order: String, genre: String? = null, revision: Int = 0): AlbumPaging =
    loadAlbumPages(api, BrowseKey("album-pages", listOf(order, genre)), revision) { offset, size ->
        val albums = api.albums(order, size, offset, genre)
        AlbumPage(albums, albums.size == size)
    }

@Composable
internal fun loadAlbumPages(
    api: Subsonic, key: BrowseKey<AlbumPages>, vararg refreshKeys: Any?,
    fetch: suspend (offset: Int, size: Int) -> AlbumPage,
): AlbumPaging {
    val entry = remember(api.server, key) { api.server.browseCache.entry(key) }
    val current by entry.value.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var retry by remember(entry) { mutableIntStateOf(0) }
    var firstError by remember(entry) { mutableStateOf<String?>(null) }
    var moreError by remember(entry) { mutableStateOf<String?>(null) }
    var loadingMore by remember(entry) { mutableStateOf(false) }

    val online = LocalPlaybackAvailability.current.online
    val catalogRevision = if (online) 0 else LocalCatalogRevision.current
    LaunchedEffect(entry, api, online, catalogRevision, *refreshKeys, retry) {
        firstError = null
        try {
            entry.update { previous ->
                val limit = previous?.nextOffset ?: PAGE_SIZE
                val albums = LinkedHashMap<String, Album>()
                var offset = 0
                var hasMore = true
                // Refresh the loaded range together so inserts and deletions cannot leave gaps between pages.
                while (hasMore && offset < limit) {
                    val size = minOf(limit - offset, MAX_REFRESH_SIZE)
                    val page = fetch(offset, size)
                    page.albums.forEach { albums.putIfAbsent(it.id, it) }
                    offset += size
                    hasMore = page.hasMore
                }
                AlbumPages(albums.values.toList(), offset, hasMore)
            }
            if (entry.value.value?.hasMore == false) moreError = null
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            if (entry.value.value == null) firstError = failure.userMessage()
        }
    }

    val loadMore: () -> Unit = {
        if (!loadingMore && current?.hasMore == true) {
            loadingMore = true
            moreError = null
            scope.launch {
                try {
                    entry.update { previous ->
                        val albums = requireNotNull(previous)
                        if (albums.hasMore) albums.append(fetch) else albums
                    }
                } catch (failure: Exception) {
                    if (failure is CancellationException) throw failure
                    moreError = failure.userMessage()
                } finally {
                    loadingMore = false
                }
            }
        }
    }
    return AlbumPaging(current?.albums.orEmpty(), loadingMore || (current == null && firstError == null),
        current?.hasMore == true, firstError ?: moreError, loadMore, { if (moreError != null) loadMore() else retry++ })
}
