package dev.eggplayer.navidrome.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.eggplayer.navidrome.data.Album
import dev.eggplayer.navidrome.data.BrowseKeys
import dev.eggplayer.navidrome.data.SearchResults
import dev.eggplayer.navidrome.data.Subsonic
import dev.eggplayer.navidrome.data.Track
import kotlinx.coroutines.delay

@Composable
fun SearchScreen(model: EggPlayerModel, api: Subsonic, navigate: (String) -> Unit, more: (Track) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var limit by rememberSaveable { mutableIntStateOf(24) }
    var filter by rememberSaveable { mutableStateOf(SearchFilter.All) }
    val historyRevision by model.history.revision.collectAsStateWithLifecycle()
    val recent = remember(api.server.key, historyRevision) { model.history.searches(api.server) }
    val focus = LocalFocusManager.current
    val term = query.trim()
    val rememberSearch = { model.history.recordSearch(api.server, term) }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Search")
        OutlinedTextField(
            query, { query = it; limit = 24 }, Modifier.fillMaxWidth().padding(horizontal = ScreenSide, vertical = 7.dp),
            placeholder = { Text("Artists, albums, or tracks") },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = if (query.isEmpty()) null else { { IconButton({ query = ""; limit = 24 }) {
                Icon(Icons.Rounded.Close, "Clear search")
            } } },
            shape = RoundedCornerShape(14.dp), singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                rememberSearch()
                focus.clearFocus()
            }),
        )
        if (term.isBlank()) {
            val (genres, retry) = loadRemote(api, BrowseKeys.genres, load = { api.genres() })
            LazyVerticalGrid(GridCells.Adaptive(148.dp), contentPadding = PaddingValues(ScreenSide),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (recent.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Recent searches", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                            TextButton({ model.history.clearSearches(api.server) }) { Text("Clear") }
                        }
                    }
                    items(recent, key = { "history:$it" }, span = { GridItemSpan(maxLineSpan) }) { past ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).clickable { query = past; limit = 24 }.padding(vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                Icon(Icons.Rounded.History, null, Modifier.size(18.dp))
                                Text(past, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton({ model.history.removeSearch(api.server, past) }) {
                                Icon(Icons.Rounded.Close, "Remove search for $past")
                            }
                        }
                    }
                }
                when (val result = genres) {
                    Remote.Loading -> item(span = { GridItemSpan(maxLineSpan) }) { Loading() }
                    is Remote.Failed -> item(span = { GridItemSpan(maxLineSpan) }) {
                        StateMessage("Couldn’t load genres", result.message, retry)
                    }
                    is Remote.Ready -> {
                    item(span = { GridItemSpan(maxLineSpan) }) { Text("Browse genres", style = MaterialTheme.typography.titleLarge) }
                    items(result.value.distinct(), key = { "genre:$it" }) { genre ->
                        val colors = MaterialTheme.colorScheme
                        Surface(Modifier.height(82.dp).clickable(role = Role.Button) { navigate("genre/$genre") },
                            shape = RoundedCornerShape(12.dp), color = colors.surfaceContainer,
                            border = if (LocalInk.current) BorderStroke(1.dp, colors.outline) else null) {
                            Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                Icon(Icons.Rounded.Folder, null, tint = colors.primary)
                                Text(genre, style = MaterialTheme.typography.titleMedium,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (result.value.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { StateMessage("No genres in this library") }
                    }
                }
            }
        } else key(term) {
            val online = LocalPlaybackAvailability.current.online
            val resultLimit = if (online) limit.coerceAtMost(500) else limit
            LazyRow(contentPadding = PaddingValues(horizontal = ScreenSide), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(SearchFilter.entries) { choice ->
                    FilterChip(filter == choice, { filter = choice }, { Text(choice.label) })
                }
            }
            RemoteContent(api, BrowseKeys.search(term, resultLimit), load = { delay(300); api.search(term, resultLimit) }) { result ->
                val shown = when (filter) {
                    SearchFilter.All -> result
                    SearchFilter.Tracks -> SearchResults(tracks = result.tracks)
                    SearchFilter.Albums -> SearchResults(albums = result.albums)
                    SearchFilter.Artists -> SearchResults(artists = result.artists)
                }
                if (shown.isEmpty) StateMessage("No results", "Try a different search or filter.")
                else {
                    val hasMore = (!online || resultLimit < 500) &&
                        listOf(shown.tracks.size, shown.albums.size, shown.artists.size).any { it >= resultLimit }
                    ResultsList(shown, model, navigate, more, onUse = rememberSearch,
                        moreResults = if (hasMore) ({ limit = resultLimit + 24 }) else null)
                }
            }
        }
    }
}

private enum class SearchFilter(val label: String) {
    All("All"), Tracks("Tracks"), Albums("Albums"), Artists("Artists"),
}

@Composable
fun ResultsList(result: SearchResults, model: EggPlayerModel, navigate: (String) -> Unit, more: (Track) -> Unit,
    moreResults: (() -> Unit)? = null, onUse: () -> Unit = {}) {
    val playback by model.playback.collectAsStateWithLifecycle()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 12.dp)) {
        if (result.tracks.isNotEmpty()) {
            item { SectionHeader("Tracks", Modifier.padding(top = 8.dp, bottom = 5.dp)) }
            itemsIndexed(result.tracks, key = { index, track -> "track:${track.id}:$index" }) { index, track ->
                TrackRow(track, { onUse(); model.play(result.tracks, index) }, { onUse(); more(track) },
                    active = playback.current?.id == track.id, onPlayNext = { onUse(); model.enqueue(listOf(track), next = true) })
            }
        }
        if (result.albums.isNotEmpty()) {
            item { SectionHeader("Albums", Modifier.padding(top = 14.dp, bottom = 4.dp)) }
            items(result.albums.distinctBy(Album::id), key = { "album:${it.id}" }) {
                CatalogRow(it.title, it.artist, it.cover, Icons.Rounded.Album) { onUse(); navigate("album/${it.id}") }
            }
        }
        if (result.artists.isNotEmpty()) {
            item { SectionHeader("Artists", Modifier.padding(top = 14.dp, bottom = 4.dp)) }
            items(result.artists.distinctBy { it.id }, key = { "artist:${it.id}" }) {
                CatalogRow(it.name, "Artist", it.cover, Icons.Rounded.Person) { onUse(); navigate("artist/${it.id}") }
            }
        }
        if (moreResults != null) item { TextButton(moreResults, Modifier.padding(horizontal = ScreenSide)) { Text("Show more results") } }
    }
}

private val albumOrders = listOf("alphabeticalByName" to "Title", "alphabeticalByArtist" to "Artist",
    "newest" to "Recently added", "recent" to "Recently played", "frequent" to "Most played")

@Composable
fun AlbumBrowser(model: EggPlayerModel, api: Subsonic, type: String, back: () -> Unit, navigate: (String) -> Unit, genre: String? = null) {
    var order by rememberSaveable(type) { mutableStateOf(type) }
    val page = loadCatalogAlbums(api, order, genre)
    val title = genre ?: when (order) {
        "recent" -> "Recently played"
        "newest" -> "Recently added"
        "frequent" -> "Most played"
        else -> "Albums"
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(title, back) {
            if (genre == null) SortMenu(albumOrders, order) { order = it }
        }
        if (genre != null) OutlinedButton({ model.playGenre(genre) }, Modifier.padding(horizontal = ScreenSide)) {
            Icon(Icons.Rounded.Shuffle, null, Modifier.padding(end = 6.dp))
            Text("Play genre mix")
        }
        LazyVerticalGrid(GridCells.Adaptive(138.dp), contentPadding = PaddingValues(ScreenSide),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            items(page.albums, key = Album::id) { album -> AlbumTile(album) { navigate("album/${album.id}") } }
            item(span = { GridItemSpan(maxLineSpan) }) {
                when {
                    page.loading -> Loading()
                    page.error != null -> StateMessage("Couldn’t load albums", page.error, page.retry)
                    page.albums.isEmpty() -> StateMessage("No albums here yet")
                    page.hasMore -> TextButton(page.loadMore, Modifier.fillMaxWidth()) { Text("Load more albums") }
                }
            }
        }
    }
}

@Composable
fun ArtistsScreen(api: Subsonic, back: () -> Unit, navigate: (String) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Artists", back)
        RemoteContent(api, BrowseKeys.artists, load = { api.artists() }) { artists ->
            if (artists.isEmpty()) StateMessage("No artists yet")
            else LazyColumn {
                items(artists.distinctBy { it.id }, key = { it.id }) { artist ->
                    CatalogRow(artist.name, "Artist", artist.cover, Icons.Rounded.Person) { navigate("artist/${artist.id}") }
                }
            }
        }
    }
}

@Composable
fun FavoritesScreen(model: EggPlayerModel, api: Subsonic, back: () -> Unit, navigate: (String) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Favorites", back)
        FavoritesContent(model, api, navigate)
    }
}

@Composable
internal fun FavoriteTracksScreen(model: EggPlayerModel, api: Subsonic, back: () -> Unit, more: (Track) -> Unit) {
    val revision by model.revision.collectAsStateWithLifecycle()
    val playback by model.playback.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Favorite tracks", back)
        RemoteContent(api, BrowseKeys.favorites, revision, load = { api.favorites() }) { result ->
            val tracks = result.tracks
            if (tracks.isEmpty()) StateMessage("No favorite tracks yet", "Star a track to see it here.")
            else {
                OutlinedButton({ model.play(tracks, shuffle = true) }, Modifier.padding(horizontal = ScreenSide),
                    enabled = LocalPlaybackAvailability.current.canPlayAny(tracks)) {
                    Icon(Icons.Rounded.Shuffle, null, Modifier.padding(end = 6.dp))
                    Text("Shuffle favorite tracks")
                }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 12.dp)) {
                    itemsIndexed(tracks, key = { index, track -> "${track.id}:$index" }) { index, track ->
                        TrackRow(track, { model.play(tracks, index) }, { more(track) },
                            active = playback.current?.id == track.id, onPlayNext = { model.enqueue(listOf(track), next = true) })
                    }
                }
            }
        }
    }
}
