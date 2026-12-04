package dev.groove.navidrome.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.groove.navidrome.data.Album
import dev.groove.navidrome.data.Artist
import dev.groove.navidrome.data.BrowseKeys
import dev.groove.navidrome.data.Playlist
import dev.groove.navidrome.data.SearchResults
import dev.groove.navidrome.data.Subsonic
import dev.groove.navidrome.data.Track

private enum class LibraryFilter(val label: String) {
    // Keep the saved enum name for the first filter when restoring an older Library screen.
    All("Favorites"), Albums("Albums"), Artists("Artists"), Playlists("Playlists"),
}

private data class LibraryEntry(
    val route: String, val title: String, val subtitle: String, val cover: String?,
    val icon: ImageVector, val circular: Boolean = false,
)

@Composable
fun LibraryScreen(model: GrooveModel, api: Subsonic, navigate: (String) -> Unit, more: (Track) -> Unit) {
    var filter by rememberSaveable { mutableStateOf(LibraryFilter.All) }
    var create by rememberSaveable { mutableStateOf(false) }
    val preferences by model.preferences.collectAsStateWithLifecycle()
    val revision by model.revision.collectAsStateWithLifecycle()
    val grid = when (filter) {
        LibraryFilter.All -> preferences.libraryFavoritesGrid
        LibraryFilter.Albums -> preferences.libraryAlbumsGrid
        LibraryFilter.Artists -> preferences.libraryArtistsGrid
        LibraryFilter.Playlists -> preferences.libraryPlaylistsGrid
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Library") {
            IconButton({ create = true }) { Icon(Icons.Rounded.Add, "New playlist") }
            IconButton({ navigate("settings") }) { Icon(Icons.Rounded.Settings, "Settings") }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = ScreenSide), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(LibraryFilter.entries) { choice ->
                FilterChip(choice == filter, { filter = choice }, { Text(choice.label) }, shape = CircleShape)
            }
        }
        Row(Modifier.fillMaxWidth().padding(end = ScreenSide), verticalAlignment = Alignment.CenterVertically) {
            LazyRow(Modifier.weight(1f), contentPadding = PaddingValues(start = ScreenSide),
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                item { LibraryShortcut("Downloads", Icons.Rounded.Download) { navigate("downloads") } }
                item { LibraryShortcut("Podcasts", Icons.Rounded.Podcasts) { navigate("podcasts") } }
            }
            FilledTonalIconButton({
                model.preferences(when (filter) {
                    LibraryFilter.All -> preferences.copy(libraryFavoritesGrid = !grid)
                    LibraryFilter.Albums -> preferences.copy(libraryAlbumsGrid = !grid)
                    LibraryFilter.Artists -> preferences.copy(libraryArtistsGrid = !grid)
                    LibraryFilter.Playlists -> preferences.copy(libraryPlaylistsGrid = !grid)
                })
            }) {
                val nextLayout = if (grid) "list" else "grid"
                Icon(if (grid) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                    "Show ${filter.label.lowercase()} in a $nextLayout")
            }
        }
        key(filter) {
            when (filter) {
                LibraryFilter.All -> FavoritesContent(model, api, navigate, more, grid)
                LibraryFilter.Albums -> LibraryAlbums(api, revision, grid, navigate)
                LibraryFilter.Artists -> RemoteContent(api, BrowseKeys.artists, revision, load = { api.artists() }) { artists ->
                    if (artists.isEmpty()) StateMessage("No artists yet")
                    else LibraryCatalog(remember(artists) { artists.map(Artist::libraryEntry) }, grid, navigate)
                }
                LibraryFilter.Playlists -> RemoteContent(api, BrowseKeys.playlists, revision, load = { api.playlists() }) { playlists ->
                    if (playlists.isEmpty()) StateMessage("No playlists yet")
                    else LibraryCatalog(remember(playlists) { playlists.map(Playlist::libraryEntry) }, grid, navigate)
                }
            }
        }
    }
    if (create) NameDialog("New playlist", "", { create = false }) { name ->
        create = false
        model.action {
            createPlaylist(name, emptyList())
            model.refresh()
            model.notify("Playlist created")
        }
    }
}

@Composable
private fun LibraryAlbums(api: Subsonic, revision: Int, grid: Boolean, navigate: (String) -> Unit) {
    val page = loadCatalogAlbums(api, "alphabeticalByName", revision = revision)
    val entries = remember(page.albums) { page.albums.map(Album::libraryEntry) }
    LibraryCatalog(entries, grid, navigate) {
        if (page.loading || page.error != null || entries.isEmpty() || page.hasMore) {
            item(key = "albums-status", span = { GridItemSpan(maxLineSpan) }) {
                when {
                    page.loading -> Loading()
                    page.error != null -> StateMessage(
                        if (entries.isEmpty()) "Couldn’t load albums" else "Couldn’t load more albums", page.error, page.retry)
                    entries.isEmpty() -> StateMessage("No albums yet")
                    else -> TextButton(page.loadMore, Modifier.fillMaxWidth()) { Text("Load more albums") }
                }
            }
        }
    }
}

@Composable
private fun LibraryCatalog(entries: List<LibraryEntry>, grid: Boolean, navigate: (String) -> Unit,
    footer: LazyGridScope.() -> Unit = {}) {
    val sorted = remember(entries) { entries.distinctBy(LibraryEntry::route).sortedBy { it.title.lowercase() } }
    LibraryItems(grid) {
        items(sorted, key = LibraryEntry::route) { entry ->
            val open: () -> Unit = { navigate(entry.route) }
            if (grid) LibraryTile(entry, open) else LibraryRow(entry, open)
        }
        footer()
    }
}

@Composable
internal fun FavoritesContent(model: GrooveModel, api: Subsonic, navigate: (String) -> Unit,
    more: (Track) -> Unit, grid: Boolean = false) {
    val revision by model.revision.collectAsStateWithLifecycle()
    RemoteContent(api, BrowseKeys.favorites, revision, load = { api.favorites() }) { result ->
        if (result.isEmpty) StateMessage("No favorites yet", "Star music to find it here.")
        else {
            if (result.tracks.isNotEmpty()) {
                OutlinedButton({ model.play(result.tracks, shuffle = true) }, Modifier.padding(horizontal = ScreenSide)) {
                    Icon(Icons.Rounded.Shuffle, null, Modifier.padding(end = 6.dp))
                    Text("Shuffle favorites")
                }
            }
            if (grid) FavoriteTiles(result, model, navigate, more)
            else ResultsList(result, model, navigate, more)
        }
    }
}

@Composable
private fun FavoriteTiles(result: SearchResults, model: GrooveModel, navigate: (String) -> Unit, more: (Track) -> Unit) {
    val playback by model.playback.collectAsStateWithLifecycle()
    val albums = remember(result.albums) { result.albums.distinctBy(Album::id) }
    val artists = remember(result.artists) { result.artists.distinctBy(Artist::id) }
    LibraryItems(grid = true) {
        if (result.tracks.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) { Text("Tracks", style = MaterialTheme.typography.titleLarge) }
            itemsIndexed(result.tracks, key = { index, track -> "track:${track.id}:$index" }) { index, track ->
                val entry = LibraryEntry("track/${track.id}", track.title, track.artist, track.cover, Icons.Rounded.MusicNote)
                LibraryTile(entry, { model.play(result.tracks, index) }, active = playback.current?.id == track.id,
                    more = { more(track) })
            }
        }
        if (albums.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) { Text("Albums", style = MaterialTheme.typography.titleLarge) }
            items(albums, key = { "album:${it.id}" }) { album ->
                LibraryTile(album.libraryEntry(), { navigate("album/${album.id}") })
            }
        }
        if (artists.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) { Text("Artists", style = MaterialTheme.typography.titleLarge) }
            items(artists, key = { "artist:${it.id}" }) { artist ->
                LibraryTile(artist.libraryEntry(), { navigate("artist/${artist.id}") })
            }
        }
    }
}

@Composable
private fun LibraryItems(grid: Boolean, content: LazyGridScope.() -> Unit) {
    LazyVerticalGrid(
        columns = if (grid) GridCells.Adaptive(128.dp) else GridCells.Fixed(1),
        modifier = Modifier.fillMaxSize(),
        contentPadding = if (grid) PaddingValues(start = ScreenSide, end = ScreenSide, top = 8.dp, bottom = 18.dp)
            else PaddingValues(bottom = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(if (grid) 18.dp else 0.dp),
        content = content,
    )
}

private fun Album.libraryEntry() = LibraryEntry("album/$id", title, artist, cover, Icons.Rounded.Album)

private fun Artist.libraryEntry() = LibraryEntry("artist/$id", name, "", cover, Icons.Rounded.Person, circular = true)

private fun Playlist.libraryEntry() = LibraryEntry("playlist/$id", name,
    if (count == 1) "1 track" else "$count tracks", cover, Icons.AutoMirrored.Rounded.PlaylistPlay)

@Composable
private fun LibraryShortcut(label: String, icon: ImageVector, open: () -> Unit) {
    TextButton(open, contentPadding = PaddingValues(horizontal = 8.dp)) {
        Icon(icon, null, Modifier.padding(end = 5.dp).size(20.dp))
        Text(label)
    }
}

@Composable
private fun LibraryRow(entry: LibraryEntry, open: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = open)
            .padding(horizontal = ScreenSide, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(entry.cover, Modifier.size(54.dp), 160,
            if (entry.circular) CircleShape else RoundedCornerShape(8.dp), entry.icon)
        TextRows(entry.title, entry.subtitle, Modifier.weight(1f))
    }
    if (LocalInk.current) HorizontalDivider(Modifier.padding(horizontal = ScreenSide))
}

@Composable
private fun LibraryTile(entry: LibraryEntry, open: () -> Unit, active: Boolean = false, more: (() -> Unit)? = null) {
    val tileShape = RoundedCornerShape(12.dp)
    Column(Modifier.clip(tileShape).clickable(role = Role.Button, onClick = open),
        verticalArrangement = Arrangement.spacedBy(9.dp),
        horizontalAlignment = if (entry.circular) Alignment.CenterHorizontally else Alignment.Start) {
        Box {
            Cover(entry.cover, Modifier.fillMaxWidth().aspectRatio(1f),
                shape = if (entry.circular) CircleShape else tileShape, fallback = entry.icon)
            if (more != null) FilledTonalIconButton(more, Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                Icon(Icons.Rounded.MoreVert, "Options for ${entry.title}")
            }
        }
        TextRows(entry.title, entry.subtitle, Modifier.padding(horizontal = 2.dp), active = active)
    }
}
