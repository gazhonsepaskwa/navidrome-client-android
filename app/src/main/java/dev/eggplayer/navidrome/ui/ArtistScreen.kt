package dev.eggplayer.navidrome.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.eggplayer.navidrome.data.Album
import dev.eggplayer.navidrome.data.Artist
import dev.eggplayer.navidrome.data.ArtistPage
import dev.eggplayer.navidrome.data.BrowseKeys
import dev.eggplayer.navidrome.data.Subsonic
import dev.eggplayer.navidrome.data.Track
import dev.eggplayer.navidrome.data.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val ArtistSongPreview = 6

@Composable
internal fun ArtistScreen(model: EggPlayerModel, api: Subsonic, id: String, back: () -> Unit,
    navigate: (String) -> Unit, more: (Track) -> Unit) {
    val (artist, retry) = loadRemote(api, BrowseKeys.artist(id), load = { api.artist(id) })
    when (artist) {
        is Remote.Ready -> ArtistCatalog(model, api, artist.value, back, navigate, more)
        else -> Column(Modifier.fillMaxSize()) {
            ScreenHeader("Artist", back)
            when (artist) {
                is Remote.Failed -> StateMessage("Couldn’t load this artist", artist.message, retry)
                else -> Loading()
            }
        }
    }
}

@Composable
private fun ArtistCatalog(model: EggPlayerModel, api: Subsonic, page: ArtistPage, back: () -> Unit,
    navigate: (String) -> Unit, more: (Track) -> Unit) {
    val artist = page.artist
    val releases = remember(page.albums) { page.albums.distinctBy(Album::id) }
    val (singles, albums) = remember(releases) { releases.partition(Album::isSingle) }
    val stars by model.stars.collectAsStateWithLifecycle()
    val playback by model.playback.collectAsStateWithLifecycle()
    val starred = stars["artistId:${artist.id}"] ?: artist.starred
    var refresh by remember { mutableIntStateOf(0) }
    var showAll by rememberSaveable(artist.id) { mutableStateOf(false) }
    var preparing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val previewLimit = ArtistSongPreview + 1
    val (preview, retryPreview) = loadRemote(api, BrowseKeys.artistSongs(artist.id, releases, previewLimit),
        load = { api.artistSongs(releases, previewLimit) })
    val (expanded, retryExpanded) = if (showAll) {
        loadRemote(api, BrowseKeys.artistSongs(artist.id, releases, Int.MAX_VALUE), load = { api.artistSongs(releases) })
    } else Remote.Loading to { }
    val previewSongs = (preview as? Remote.Ready)?.value
    val allSongs = (expanded as? Remote.Ready)?.value ?: previewSongs?.takeIf { it.size < previewLimit }
    val visibleSongs = allSongs ?: previewSongs.orEmpty().take(ArtistSongPreview)
    val songCount = when {
        releases.isEmpty() -> null
        releases.all { it.songCount != null } -> releases.sumOf { it.songCount!!.toLong() }
        else -> allSongs?.size?.toLong()
    }
    val genre = releases.firstNotNullOfOrNull(Album::genre) ?: visibleSongs.firstNotNullOfOrNull(Track::genre)
    val count = songCount?.let { if (it == 1L) "1 song" else "$it songs" }
        ?: releases.size.takeIf { it > 0 }?.let { if (it == 1) "1 release" else "$it releases" }
    val metadata = listOfNotNull(count, genre).joinToString(" · ")

    fun playArtist(shuffle: Boolean) {
        if (preparing) return
        preparing = true
        scope.launch {
            try {
                val tracks = allSongs ?: api.artistSongs(releases)
                if (model.server.value !== api.server) return@launch
                if (tracks.isEmpty()) model.notify("No songs for this artist.") else model.play(tracks, shuffle = shuffle)
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                model.notify(failure.userMessage())
            } finally {
                preparing = false
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item("artist-hero") {
            ArtistHero(artist, artist.cover ?: releases.firstNotNullOfOrNull(Album::cover), metadata, back) { refresh++ }
        }
        item("artist-actions") {
            Row(Modifier.fillMaxWidth().padding(horizontal = ScreenSide, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val playEnabled = releases.isNotEmpty() && !preparing
                Button({ playArtist(shuffle = false) }, Modifier.weight(1f).heightIn(min = 52.dp), enabled = playEnabled) {
                    Icon(Icons.Rounded.PlayArrow, null, Modifier.padding(end = 6.dp))
                    Text(if (preparing) "Loading…" else "Play all")
                }
                FilledTonalIconButton({ playArtist(shuffle = true) }, Modifier.size(52.dp), enabled = playEnabled) {
                    Icon(Icons.Rounded.Shuffle, "Shuffle artist songs")
                }
                OutlinedIconButton({ model.favorite("artistId", artist.id, !starred) }, Modifier.size(52.dp)) {
                    Icon(if (starred) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        if (starred) "Remove artist from favorites" else "Add artist to favorites")
                }
            }
        }
        if (releases.isEmpty()) item("artist-empty") { StateMessage("No albums for this artist") }
        else {
            item("artist-songs") { SectionHeader("Songs", Modifier.padding(top = 8.dp, bottom = 4.dp)) }
            itemsIndexed(visibleSongs, key = { _, track -> "song:${track.id}" }) { index, track ->
                TrackRow(track, { model.play(visibleSongs, index) }, { more(track) },
                    active = playback.current?.id == track.id,
                    subtitle = listOf(track.album, formatTime(track.duration * 1000L).takeIf { track.duration > 0 }.orEmpty())
                        .filter(String::isNotBlank).joinToString(" · "),
                    onPlayNext = { model.enqueue(listOf(track), next = true) })
            }
            if (visibleSongs.isEmpty() || (showAll && expanded !is Remote.Ready)) item("artist-songs-state") {
                when (val state = if (showAll) expanded else preview) {
                    Remote.Loading -> Loading()
                    is Remote.Failed -> StateMessage("Couldn’t load songs", state.message,
                        if (showAll) retryExpanded else retryPreview)
                    is Remote.Ready -> StateMessage("No songs for this artist")
                }
            }
            if (showAll || (previewSongs?.size ?: 0) > ArtistSongPreview) item("artist-expand-songs") {
                TextButton({ showAll = !showAll }, Modifier.padding(horizontal = ScreenSide)) {
                    Text(if (showAll) "Show fewer songs" else "Show all songs")
                }
            }
        }
        for ((title, catalog) in listOf("Albums in your library" to albums, "Singles" to singles)) {
            if (catalog.isNotEmpty()) item(title) {
                SectionHeader(title, Modifier.padding(top = 18.dp, bottom = 10.dp))
                AlbumRail(catalog) { navigate("album/${it.id}") }
            }
        }
        item("artist-updates") {
            Column(Modifier.padding(horizontal = ScreenSide, vertical = 16.dp)) {
                ArtistUpdatesPanel(model, api, artist, refresh)
            }
        }
    }
}

@Composable
private fun ArtistHero(artist: Artist, cover: String?, metadata: String, back: () -> Unit, refresh: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ink = LocalInk.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val artworkHeight = (maxWidth * 0.80f).coerceIn(240.dp, 380.dp)
        val artwork = Modifier.fillMaxWidth().height(artworkHeight)
        Cover(cover, artwork, 1100, RectangleShape, Icons.Rounded.Person)
        if (!ink) Box(artwork.background(Brush.verticalGradient(
            0f to Color.Transparent,
            0.38f to Color.Transparent,
            0.72f to colors.background.copy(alpha = 0.91f),
            1f to colors.background,
        )))
        Column(Modifier.fillMaxWidth().padding(top = if (ink) artworkHeight + 12.dp else artworkHeight - 64.dp)
            .padding(horizontal = ScreenSide), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(artist.name, style = MaterialTheme.typography.displayLarge, color = colors.onBackground)
            if (metadata.isNotEmpty()) Text(metadata, style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = ScreenSide, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween) {
            FilledTonalIconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            FilledTonalIconButton(refresh) { Icon(Icons.Rounded.Refresh, "Refresh artist updates") }
        }
    }
}
