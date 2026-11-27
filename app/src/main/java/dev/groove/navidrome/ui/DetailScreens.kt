package dev.groove.navidrome.ui

import androidx.annotation.OptIn
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.exoplayer.offline.Download
import androidx.media3.common.util.UnstableApi
import dev.groove.navidrome.data.Album
import dev.groove.navidrome.data.BrowseKeys
import dev.groove.navidrome.data.Server
import dev.groove.navidrome.data.Subsonic
import dev.groove.navidrome.data.Track
import dev.groove.navidrome.media.SavedTrack
import dev.groove.navidrome.media.TransferProgress
import kotlinx.coroutines.delay

@Composable
fun AlbumScreen(model: GrooveModel, api: Subsonic, id: String, back: () -> Unit, navigate: (String) -> Unit,
    more: (Track) -> Unit, download: (List<Track>) -> Unit) {
    val stars by model.stars.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Album", back)
        RemoteContent(api, BrowseKeys.album(id), load = { api.album(id) }) { (album, tracks) ->
            LaunchedEffect(api.server, tracks) { model.refreshEpisodeBookmarks(api.server, tracks) }
            val starred = stars["albumId:$id"] ?: album.starred
            CollectionList(model, album.title, album.artist, album.cover, tracks, { index, track -> more(track) },
                download = download,
                secondary = if (album.year > 0) album.year.toString() else null,
                onArtist = tracks.firstNotNullOfOrNull { it.artistId }?.let { artist -> ({ navigate("artist/$artist") }) },
                favorite = starred to { model.favorite("albumId", id, !starred) })
        }
    }
}

@Composable
internal fun LibraryMixScreen(model: GrooveModel, api: Subsonic, back: () -> Unit, more: (Track) -> Unit) {
    val (mix, retry) = loadRemote(api, BrowseKeys.libraryMix, load = api::libraryMix)
    val playback by model.playback.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Library mix", back)
        when (mix) {
            Remote.Loading -> Loading()
            is Remote.Failed -> StateMessage("Couldn’t load Library mix", mix.message, retry)
            is Remote.Ready -> {
                val tracks = mix.value
                if (tracks.isEmpty()) {
                    StateMessage("No tracks in this mix", retry = retry)
                } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 17.dp)) {
                    item {
                        Button({ model.play(tracks) }, Modifier.padding(horizontal = ScreenSide, vertical = 10.dp)) {
                            Icon(Icons.Rounded.PlayArrow, null, Modifier.padding(end = 6.dp))
                            Text("Play mix")
                        }
                    }
                    itemsIndexed(tracks) { index, track ->
                        TrackRow(track, { model.play(tracks, index) }, { more(track) },
                            active = playback.current?.id == track.id,
                            onPlayNext = { model.enqueue(listOf(track), next = true) })
                    }
                }
            }
        }
    }
}

@Composable
fun ArtistScreen(model: GrooveModel, api: Subsonic, id: String, back: () -> Unit, navigate: (String) -> Unit) {
    val stars by model.stars.collectAsStateWithLifecycle()
    var refresh by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Artist", back) {
            IconButton({ refresh++ }) { Icon(Icons.Rounded.Refresh, "Refresh artist updates") }
        }
        RemoteContent(api, BrowseKeys.artist(id), load = { api.artist(id) }) { (artist, albums) ->
            val starred = stars["artistId:$id"] ?: artist.starred
            LazyVerticalGrid(GridCells.Adaptive(135.dp), contentPadding = PaddingValues(ScreenSide),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(15.dp)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.fillMaxWidth().padding(bottom = 5.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(11.dp)) {
                        Cover(artist.cover, Modifier.size(145.dp), 480, CircleShape, Icons.Rounded.Person)
                        Text(artist.name, style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center)
                        if (albums.isNotEmpty()) Button({ model.playArtist(id) }) {
                            Icon(Icons.Rounded.Shuffle, null, Modifier.padding(end = 6.dp))
                            Text("Play artist mix")
                        }
                        TextButton({ model.favorite("artistId", id, !starred) }) {
                            Icon(if (starred) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, null)
                            Text(if (starred) " Starred" else " Star artist")
                        }
                    }
                }
                item(key = "artist-updates", span = { GridItemSpan(maxLineSpan) }) {
                    ArtistUpdatesPanel(model, api, artist, refresh)
                }
                item(span = { GridItemSpan(maxLineSpan) }) { Text("Albums in your library", style = MaterialTheme.typography.titleLarge) }
                items(albums.distinctBy(Album::id), key = Album::id) { album ->
                    AlbumTile(album) { navigate("album/${album.id}") }
                }
                if (albums.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { StateMessage("No albums for this artist") }
            }
        }
    }
}

@Composable
fun PlaylistScreen(model: GrooveModel, api: Subsonic, id: String, back: () -> Unit,
    menu: (TrackMenu) -> Unit, download: (List<Track>) -> Unit) {
    val revision by model.revision.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        RemoteContent(api, BrowseKeys.playlist(id), revision, load = { api.playlist(id) }) { (playlist, tracks) ->
            val editable = playlist.owner == api.server.user
            var dropdown by remember { mutableStateOf(false) }
            var rename by remember { mutableStateOf(false) }
            var delete by remember { mutableStateOf(false) }
            ScreenHeader("Playlist", back) {
                if (editable) Box {
                    IconButton({ dropdown = true }) { Icon(Icons.Rounded.MoreVert, "Playlist options") }
                    DropdownMenu(dropdown, { dropdown = false }) {
                        DropdownMenuItem({ Text("Rename") }, { dropdown = false; rename = true },
                            leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                        DropdownMenuItem({ Text("Delete playlist") }, { dropdown = false; delete = true },
                            leadingIcon = { Icon(Icons.Rounded.Delete, null) })
                    }
                }
            }
            CollectionList(model, playlist.name, "${tracks.size} tracks", playlist.cover, tracks,
                more = { index, track -> menu(TrackMenu(track, id.takeIf { editable }, index.takeIf { editable })) },
                download = download)
            if (rename) NameDialog("Rename playlist", playlist.name, { rename = false }) { name ->
                rename = false
                model.action { renamePlaylist(id, name); model.refresh() }
            }
            if (delete) AlertDialog(onDismissRequest = { delete = false }, title = { Text("Delete ${playlist.name}?") },
                dismissButton = { TextButton({ delete = false }) { Text("Cancel") } },
                confirmButton = { TextButton({
                    delete = false
                    model.action { deletePlaylist(id); model.refresh(); back() }
                }) { Text("Delete") } })
        }
    }
}

private data class CollectionTrack(val index: Int, val track: Track, val occurrence: Int)

@Composable
private fun CollectionList(model: GrooveModel, title: String, subtitle: String, cover: String?, tracks: List<Track>,
    more: (Int, Track) -> Unit, download: (List<Track>) -> Unit, secondary: String? = null,
    onArtist: (() -> Unit)? = null, favorite: Pair<Boolean, () -> Unit>? = null) {
    val playback by model.playback.collectAsStateWithLifecycle()
    var filtering by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(tracks, query) {
        val term = query.trim()
        val counts = mutableMapOf<String, Int>()
        tracks.mapIndexedNotNull { index, track ->
            val occurrence = counts.getOrDefault(track.id, 0)
            counts[track.id] = occurrence + 1
            if (term.isEmpty() || track.title.contains(term, true) ||
                track.artist.contains(term, true) || track.album.contains(term, true)) {
                CollectionTrack(index, track, occurrence)
            } else null
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 17.dp)) {
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = ScreenSide, vertical = 11.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Cover(cover, Modifier.align(Alignment.CenterHorizontally).widthIn(max = 280.dp)
                    .fillMaxWidth(.75f).aspectRatio(1f), 680, fallback = Icons.Rounded.Album)
                Text(title, style = MaterialTheme.typography.headlineLarge)
                if (onArtist != null) TextButton(onArtist, contentPadding = PaddingValues(horizontal = 0.dp)) {
                    Text(subtitle)
                } else Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (secondary != null) Text(secondary, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Button({ model.play(tracks) }, enabled = tracks.isNotEmpty()) {
                        Icon(Icons.Rounded.PlayArrow, null)
                        Text("Play")
                    }
                    IconButton({ model.play(tracks, shuffle = true) }, enabled = tracks.isNotEmpty()) {
                        Icon(Icons.Rounded.Shuffle, "Shuffle")
                    }
                    IconButton({ download(tracks) }, enabled = tracks.isNotEmpty()) { Icon(Icons.Rounded.Download, "Download all") }
                    IconButton({ model.enqueue(tracks) }, enabled = tracks.isNotEmpty()) {
                        Icon(Icons.AutoMirrored.Rounded.QueueMusic, "Add collection to queue")
                    }
                    if (favorite != null) IconButton(favorite.second) {
                        Icon(if (favorite.first) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            if (favorite.first) "Remove from favorites" else "Add to favorites")
                    }
                }
                if (tracks.isNotEmpty()) {
                    if (filtering) Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(query, { query = it }, Modifier.weight(1f),
                            label = { Text("Filter tracks") }, singleLine = true)
                        TextButton({
                            query = ""
                            filtering = false
                        }) { Text("Clear") }
                    } else TextButton({ filtering = true }) {
                        Icon(Icons.Rounded.Search, null, Modifier.padding(end = 6.dp))
                        Text("Find in collection")
                    }
                }
            }
        }
        if (tracks.isEmpty()) item { StateMessage("No tracks yet") }
        if (tracks.isNotEmpty() && shown.isEmpty()) item { StateMessage("No matching tracks") }
        items(shown, key = { row -> "${row.track.id}:${row.occurrence}" }) { (index, track) ->
            TrackRow(track, { model.play(tracks, index) }, { more(index, track) }, active = playback.current?.id == track.id,
                index = index + 1, onPlayNext = { model.enqueue(listOf(track), next = true) })
        }
    }
}

private val downloadOrders = listOf("title" to "Title", "artist" to "Artist", "newest" to "Newest first")

@OptIn(UnstableApi::class)
@Composable
fun DownloadsScreen(model: GrooveModel, server: Server, back: () -> Unit) {
    val downloads by model.downloads.collectAsStateWithLifecycle()
    var order by rememberSaveable { mutableStateOf("title") }
    val context = LocalContext.current
    val entries = remember(downloads, server.key, order) {
        val mine = downloads.values.filter { it.account == server.key }
        when (order) {
            "newest" -> mine.sortedByDescending(SavedTrack::savedAt)
            "artist" -> mine.sortedWith(compareBy<SavedTrack> { it.track.artist.lowercase() }.thenBy { it.track.title.lowercase() })
            else -> mine.sortedBy { it.track.title.lowercase() }
        }
    }
    val active = entries.any { it.state == Download.STATE_DOWNLOADING }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ink = LocalInk.current
    val progress by produceState<Map<String, TransferProgress>>(emptyMap(), active, lifecycle, ink, server.key) {
        if (!active) value = emptyMap()
        else lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = model.graph.offline.progress(server)
                delay(if (ink) 3_000 else 850)
            }
        }
    }
    val available = remember(entries) { entries.filter(SavedTrack::complete).map(SavedTrack::track) }
    var remove by remember { mutableStateOf<Track?>(null) }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Downloads", back) { if (entries.isNotEmpty()) SortMenu(downloadOrders, order) { order = it } }
        if (entries.isEmpty()) StateMessage("No downloads yet", "Download a track, album, or playlist for offline listening.")
        else LazyColumn(contentPadding = PaddingValues(bottom = 14.dp)) {
            if (available.isNotEmpty()) item {
                Button({ model.play(available) }, Modifier.padding(horizontal = ScreenSide, vertical = 12.dp)) {
                    Icon(Icons.Rounded.PlayArrow, null)
                    Text("Play downloads")
                }
            }
            items(entries, key = SavedTrack::id) { item ->
                val transfer = progress[item.id]
                val status = when (item.state) {
                    Download.STATE_COMPLETED -> item.track.artist
                    Download.STATE_DOWNLOADING -> when {
                        transfer?.fraction != null -> "Downloading · ${(transfer.fraction * 100).toInt()}%"
                        transfer != null && transfer.bytes > 0L -> "Downloading · ${Formatter.formatShortFileSize(context, transfer.bytes)}"
                        else -> "Downloading…"
                    }
                    Download.STATE_FAILED -> "Failed · tap to retry"
                    Download.STATE_STOPPED -> "Paused · tap to resume"
                    Download.STATE_REMOVING -> "Removing…"
                    else -> "Waiting for network…"
                }
                TrackRow(item.track, {
                    when {
                        item.complete -> model.play(available, available.indexOf(item.track))
                        item.state == Download.STATE_FAILED || item.state == Download.STATE_STOPPED ->
                            model.saveOffline(listOf(item.track))
                    }
                }, null, subtitle = status, onPlayNext = if (item.complete) {
                    { model.enqueue(listOf(item.track), next = true) }
                } else null, trailing = {
                    IconButton({ remove = item.track }) { Icon(Icons.Rounded.Delete, "Remove download") }
                })
                if (item.state == Download.STATE_DOWNLOADING && transfer?.fraction != null) {
                    LinearProgressIndicator({ transfer.fraction }, Modifier.fillMaxWidth().padding(horizontal = ScreenSide))
                }
            }
        }
    }
    remove?.let { track ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("Remove ${track.title} from downloads?") },
            dismissButton = { TextButton({ remove = null }) { Text("Cancel") } },
            confirmButton = { TextButton({ remove = null; model.removeOffline(track) }) { Text("Remove") } })
    }
}

@Composable
fun NameDialog(title: String, initial: String, cancel: () -> Unit, confirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = cancel, title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true) },
        dismissButton = { TextButton(cancel) { Text("Cancel") } },
        confirmButton = { TextButton({ confirm(name.trim()) }, enabled = name.isNotBlank()) { Text("Save") } })
}
