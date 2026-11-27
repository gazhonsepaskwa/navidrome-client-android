package dev.groove.navidrome.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.groove.navidrome.data.Album
import dev.groove.navidrome.data.Artist
import dev.groove.navidrome.data.BrowseKeys
import dev.groove.navidrome.data.Playlist
import dev.groove.navidrome.data.Subsonic

private enum class LibraryFilter(val label: String) {
    All("All"), Albums("Albums"), Artists("Artists"), Playlists("Playlists");

    fun includes(type: LibraryFilter) = this == All || this == type
}

private data class LibraryEntry(
    val route: String, val title: String, val subtitle: String, val cover: String?, val type: LibraryFilter,
)

@Composable
fun LibraryScreen(model: GrooveModel, api: Subsonic, navigate: (String) -> Unit) {
    var filter by rememberSaveable { mutableStateOf(LibraryFilter.All) }
    var create by rememberSaveable { mutableStateOf(false) }
    val revision by model.revision.collectAsStateWithLifecycle()
    val (artists, retryArtists) = loadRemote(api, BrowseKeys.artists, revision, load = { api.artists() })
    val (playlists, retryPlaylists) = loadRemote(api, BrowseKeys.playlists, revision, load = { api.playlists() })
    val albumPage = loadCatalogAlbums(api, "alphabeticalByName", revision = revision)
    val albums = albumPage.albums
    val entries = remember(filter, albums, artists, playlists) {
        buildList {
            if (filter.includes(LibraryFilter.Albums)) albums.forEach { add(it.libraryEntry()) }
            if (filter.includes(LibraryFilter.Artists)) (artists as? Remote.Ready)?.value.orEmpty()
                .forEach { add(it.libraryEntry()) }
            if (filter.includes(LibraryFilter.Playlists)) (playlists as? Remote.Ready)?.value.orEmpty()
                .forEach { add(it.libraryEntry()) }
        }.distinctBy(LibraryEntry::route).sortedBy { it.title.lowercase() }
    }
    val lastAlbum = entries.lastOrNull { it.type == LibraryFilter.Albums }?.route
    val allLoaded = (!filter.includes(LibraryFilter.Albums) || !albumPage.loading && albumPage.error == null) &&
        (!filter.includes(LibraryFilter.Artists) || artists is Remote.Ready) &&
        (!filter.includes(LibraryFilter.Playlists) || playlists is Remote.Ready)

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
        LazyRow(contentPadding = PaddingValues(horizontal = ScreenSide), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            item { LibraryShortcut("Favorites", Icons.Rounded.Favorite) { navigate("favorites") } }
            item { LibraryShortcut("Downloads", Icons.Rounded.Download) { navigate("downloads") } }
            item { LibraryShortcut("Podcasts", Icons.Rounded.Podcasts) { navigate("podcasts") } }
        }
        key(filter) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 18.dp)) {
                items(entries, key = LibraryEntry::route) { entry ->
                    LibraryRow(entry) { navigate(entry.route) }
                    if (lastAlbum == entry.route) {
                        when {
                            albumPage.loading -> Loading()
                            albumPage.error != null -> StateMessage("Couldn’t load more albums", albumPage.error, albumPage.retry)
                            albumPage.hasMore -> TextButton(albumPage.loadMore, Modifier.padding(horizontal = ScreenSide)) {
                                Text("Load more albums")
                            }
                        }
                    }
                }
                if (filter.includes(LibraryFilter.Albums) && lastAlbum == null) {
                    when {
                        albumPage.loading -> item("albums-loading") { Loading() }
                        albumPage.error != null -> item("albums-error") {
                            StateMessage("Couldn’t load albums", albumPage.error, albumPage.retry)
                        }
                    }
                }
                if (filter.includes(LibraryFilter.Artists) && artists is Remote.Failed) item("artists-error") {
                    StateMessage("Couldn’t load artists", (artists as Remote.Failed).message, retryArtists)
                }
                if (filter.includes(LibraryFilter.Playlists) && playlists is Remote.Failed) item("playlists-error") {
                    StateMessage("Couldn’t load playlists", (playlists as Remote.Failed).message, retryPlaylists)
                }
                if (entries.isEmpty()) {
                    if (allLoaded) item("empty") {
                        StateMessage(if (filter == LibraryFilter.All) "Your library is empty"
                            else "No ${filter.label.lowercase()} yet")
                    }
                    else if ((filter.includes(LibraryFilter.Artists) && artists is Remote.Loading) ||
                        (filter.includes(LibraryFilter.Playlists) && playlists is Remote.Loading)) {
                        item("library-loading") { Loading() }
                    }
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

private fun Album.libraryEntry() = LibraryEntry("album/$id", title, "Album · $artist", cover, LibraryFilter.Albums)

private fun Artist.libraryEntry() = LibraryEntry("artist/$id", name, "Artist", cover, LibraryFilter.Artists)

private fun Playlist.libraryEntry() = LibraryEntry("playlist/$id", name,
    if (count == 1) "Playlist · 1 track" else "Playlist · $count tracks", cover, LibraryFilter.Playlists)

@Composable
private fun LibraryShortcut(label: String, icon: ImageVector, open: () -> Unit) {
    TextButton(open, contentPadding = PaddingValues(horizontal = 8.dp)) {
        Icon(icon, null, Modifier.padding(end = 5.dp).size(20.dp))
        Text(label)
    }
}

@Composable
private fun LibraryRow(entry: LibraryEntry, open: () -> Unit) {
    val icon = when (entry.type) {
        LibraryFilter.Artists -> Icons.Rounded.Person
        LibraryFilter.Playlists -> Icons.AutoMirrored.Rounded.PlaylistPlay
        else -> Icons.Rounded.Album
    }
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = open)
            .padding(horizontal = ScreenSide, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(entry.cover, Modifier.size(54.dp), 160,
            if (entry.type == LibraryFilter.Artists) CircleShape else RoundedCornerShape(8.dp), icon)
        TextRows(entry.title, entry.subtitle, Modifier.weight(1f))
    }
    if (LocalInk.current) HorizontalDivider(Modifier.padding(horizontal = ScreenSide))
}
