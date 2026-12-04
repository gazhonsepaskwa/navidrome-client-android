package dev.eggplayer.navidrome.media

import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures.immediateFuture
import com.google.common.util.concurrent.ListenableFuture
import dev.eggplayer.navidrome.R
import dev.eggplayer.navidrome.data.Album
import dev.eggplayer.navidrome.data.Server
import dev.eggplayer.navidrome.data.Track
import dev.eggplayer.navidrome.appGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.guava.future

private const val MAX_ALBUM_BATCH_SIZE = 500

@OptIn(UnstableApi::class)
class CarLibrary(private val context: Context, private val scope: CoroutineScope) : MediaLibrarySession.Callback {
    private val graph get() = context.appGraph
    private val destinations = listOf(folder("recent", "Recently played"), folder("library", "Library"),
        folder("favorites", "Favorites"), folder("downloads", "Downloads"))
    private val library = listOf(folder("albums", "Albums"), folder("artists", "Artists"), folder("playlists", "Playlists"))

    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
        if (!isAllowed(context, session, controller)) return MediaSession.ConnectionResult.reject()
        if (controller.uid >= 0 && controller.packageName != context.packageName) {
            runCatching {
                context.grantUriPermission(controller.packageName, CoverProvider.root(context),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
            }
        }
        return super.onConnect(session, controller)
    }

    override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?) =
        immediateFuture(LibraryResult.ofItem(folder(ROOT, context.getString(R.string.app_name)), params))

    override fun onGetChildren(
        session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
        page: Int, pageSize: Int, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
        val server = graph.settings.server.value
            ?: return@future LibraryResult.ofItemList(emptyList(), params)
        val api = graph.api(server)
        val offset = page.toLong() * pageSize
        // Media3 uses this sentinel for legacy browsers that omit pagination.
        val size = if (page == 0 && pageSize == Int.MAX_VALUE &&
            browser.controllerVersion == MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION
        ) MAX_ALBUM_BATCH_SIZE else pageSize
        val items = when (parentId) {
            "recent", "albums" -> {
                val order = if (parentId == "recent") "recent" else "alphabeticalByName"
                loadCarAlbumPage(offset, size) { start, count -> api.albums(order, count, start) }
                    .map { album(server, it) }
            }
            else -> {
                val all = when {
                    parentId == ROOT -> destinations
                    parentId == "library" -> library
                    parentId == "artists" -> api.artists().map { folder("artist:${it.id}", it.name, server, it.cover) }
                    parentId == "playlists" -> api.playlists().map { folder("playlist:${it.id}", it.name, server, it.cover) }
                    parentId == "favorites" -> api.favorites().tracks.map { browseTrack(server, it) }
                    parentId == "downloads" -> {
                        graph.offline.loaded.await()
                        graph.offline.entries.value.values.filter { it.account == server.key && it.complete }
                            .map { browseTrack(server, it.track) }
                    }
                    parentId.startsWith("album:") -> api.album(parentId.substringAfter(':')).tracks.map { browseTrack(server, it) }
                    parentId.startsWith("artist:") -> api.artist(parentId.substringAfter(':')).albums.map { album(server, it) }
                    parentId.startsWith("playlist:") -> api.playlist(parentId.substringAfter(':')).tracks.map { browseTrack(server, it) }
                    else -> emptyList()
                }
                val start = offset.coerceAtMost(all.size.toLong()).toInt()
                val end = (offset + size).coerceAtMost(all.size.toLong()).toInt()
                all.subList(start, end)
            }
        }
        LibraryResult.ofItemList(if (graph.settings.server.value?.key == server.key) items else emptyList(), params)
    }

    override fun onGetItem(
        session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
        val server = graph.settings.server.value ?: return@future LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        val api = graph.api(server)
        val id = mediaId.substringAfter(':')
        val item = when {
            mediaId.startsWith("track:") -> browseTrack(server, resolveTrack(server, id))
            mediaId.startsWith("album:") -> album(server, api.album(id).item)
            mediaId.startsWith("artist:") -> api.artist(id).artist.let { folder(mediaId, it.name, server, it.cover) }
            mediaId.startsWith("playlist:") -> api.playlist(id).item.let { folder(mediaId, it.name, server, it.cover) }
            mediaId == ROOT -> folder(ROOT, context.getString(R.string.app_name))
            else -> (destinations + library).firstOrNull { it.mediaId == mediaId }
        }
        if (item == null) LibraryResult.ofError(SessionError.ERROR_BAD_VALUE) else LibraryResult.ofItem(item, null)
    }

    override fun onSearch(
        session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> = scope.future {
        val server = graph.settings.server.value ?: return@future LibraryResult.ofVoid()
        val count = search(server, query, 40, 0).size
        session.notifySearchResultChanged(browser, query, count, params)
        LibraryResult.ofVoid()
    }

    override fun onGetSearchResult(
        session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String,
        page: Int, pageSize: Int, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
        val server = graph.settings.server.value ?: return@future LibraryResult.ofItemList(emptyList(), params)
        // Limit the result set to the same 40 entries reported to the browser.
        val start = (page.toLong() * pageSize).coerceAtMost(40).toInt()
        LibraryResult.ofItemList(search(server, query, 40, 0).drop(start).take(pageSize), params)
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>,
    ): ListenableFuture<List<MediaItem>> = scope.future {
        val server = graph.settings.server.value ?: return@future emptyList()
        graph.offline.loaded.await()
        val api = graph.api(server)
        val resolved = mediaItems.flatMap { item ->
            val query = item.requestMetadata.searchQuery
            when {
                controller.packageName == context.packageName && item.track() != null -> listOfNotNull(item.track())
                item.mediaId.startsWith("track:") -> listOf(resolveTrack(server, item.mediaId.substringAfter(':')))
                item.mediaId.startsWith("album:") -> api.album(item.mediaId.substringAfter(':')).tracks
                item.mediaId.startsWith("playlist:") -> api.playlist(item.mediaId.substringAfter(':')).tracks
                query != null -> api.tracksForVoiceSearch(query)
                else -> emptyList()
            }
        }
        if (graph.settings.server.value?.key == server.key) resolved.map { graph.item(server, it) } else emptyList()
    }

    override fun onPlaybackResumption(
        mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
        val server = graph.settings.server.value ?: error("No server connected.")
        graph.offline.loaded.await()
        val saved = graph.queue.restore(server) ?: error("Nothing to resume.")
        mediaSession.player.shuffleModeEnabled = saved.shuffle
        mediaSession.player.repeatMode = saved.repeat
        MediaSession.MediaItemsWithStartPosition(saved.tracks.map { graph.item(server, it) }, saved.index, saved.position)
    }

    private suspend fun search(server: Server, query: String, size: Int, offset: Int): List<MediaItem> {
        if (query.isBlank()) return emptyList()
        val result = graph.api(server).search(query, size, offset)
        return (result.tracks.map { browseTrack(server, it) } + result.albums.map { album(server, it) } +
            result.artists.map { folder("artist:${it.id}", it.name, server, it.cover) }).take(size)
    }

    private suspend fun resolveTrack(server: Server, id: String): Track {
        graph.offline.loaded.await()
        return graph.offline.entries.value.values.firstOrNull { it.account == server.key && it.track.id == id && it.complete }
            ?.track ?: graph.api(server).song(id)
    }

    private fun browseTrack(server: Server, track: Track): MediaItem = MediaItem.Builder()
        .setMediaId("track:${track.id}").setMediaMetadata(trackMetadata(track, graph.trackArtwork(server, track)))
        .build()

    private fun album(server: Server, album: Album) =
        folder("album:${album.id}", album.title, server, album.cover, album.artist)

    private fun folder(id: String, title: String, server: Server? = null, art: String? = null, subtitle: String? = null) =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setSubtitle(subtitle).setIsBrowsable(true).setIsPlayable(false)
                .setArtworkUri(server?.let { CoverProvider.uri(context, it, art) })
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).build()
        ).build()

    companion object {
        const val ROOT = "root"
        const val ROOT_CHILDREN = 4

        fun isAllowed(context: Context, session: MediaSession, controller: MediaSession.ControllerInfo) =
            controller.packageName == context.packageName || controller.isTrusted ||
                session.isMediaNotificationController(controller) || session.isAutomotiveController(controller) ||
                session.isAutoCompanionController(controller)
    }
}

internal suspend fun <T> loadCarAlbumPage(
    offset: Long, size: Int, load: suspend (offset: Int, size: Int) -> List<T>,
): List<T> {
    val items = mutableListOf<T>()
    var nextOffset = offset
    while (items.size < size && nextOffset <= Int.MAX_VALUE) {
        val count = minOf(size - items.size, MAX_ALBUM_BATCH_SIZE)
        val batch = load(nextOffset.toInt(), count)
        items.addAll(batch)
        if (batch.size < count) break
        nextOffset += batch.size
    }
    return items
}
