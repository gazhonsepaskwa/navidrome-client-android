package dev.groove.navidrome.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.groove.navidrome.data.Album
import dev.groove.navidrome.data.BrowseKey
import dev.groove.navidrome.data.BrowseKeys
import dev.groove.navidrome.data.PodcastShow
import dev.groove.navidrome.data.Server
import dev.groove.navidrome.data.Subsonic
import dev.groove.navidrome.data.Track
import dev.groove.navidrome.data.isPodcastLabel
import dev.groove.navidrome.data.userMessage
import dev.groove.navidrome.data.youtubeHandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

@Composable
fun PodcastsScreen(model: GrooveModel, server: Server, back: () -> Unit, navigate: (String) -> Unit,
    requestNotifications: () -> Unit) {
    val shows = followedPodcasts(model, server)
    var add by rememberSaveable { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Podcasts", back) { TextButton({ add = "rss" }) { Text("Add RSS feed") } }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 20.dp)) {
            item {
                CatalogRow("From Navidrome", "Browse shows in your server library", null, Icons.Rounded.Cloud) {
                    navigate("podcasts-server")
                }
            }
            item {
                CatalogRow("Link a YouTube channel", "Listen to uploads as audio episodes", null, Icons.Rounded.Podcasts) {
                    add = "youtube"
                }
            }
            if (shows == null) item { Loading() }
            else if (shows.isEmpty()) item { StateMessage("No followed shows", "Add a show’s RSS feed to follow it.") }
            else {
                item { SectionHeader("Followed shows", Modifier.padding(vertical = 12.dp)) }
                items(shows, key = PodcastShow::id) { show ->
                    val count = when {
                        show.episodes.size == 1 -> "1 episode"
                        else -> "${show.episodes.size} episodes"
                    }
                    CatalogRow(show.title, count, show.cover, Icons.Rounded.Podcasts) {
                        navigate("podcast-rss/${show.id}")
                    }
                }
            }
        }
    }
    if (add != null) AddFeedDialog(model, server, youtube = add == "youtube", close = { add = null }) {
        navigate("podcast-rss/${it.id}")
        if (model.preferences.value.podcastNotifications) requestNotifications()
    }
}

@Composable
internal fun followedPodcasts(model: GrooveModel, server: Server): List<PodcastShow>? {
    val store = model.graph.podcasts
    val shows by remember(server) { store.shows(server) }.collectAsStateWithLifecycle()
    LaunchedEffect(server, store) { store.loadShows(server) }
    return shows
}

@Composable
private fun AddFeedDialog(model: GrooveModel, server: Server, youtube: Boolean, close: () -> Unit,
    open: (PodcastShow) -> Unit) {
    var address by rememberSaveable { mutableStateOf("") }
    var audioFeed by rememberSaveable { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (youtube) "Link a YouTube channel" else "Follow a podcast") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(address, { address = it; error = null }, Modifier.fillMaxWidth(),
                    singleLine = true, enabled = !loading,
                    label = { Text(if (youtube) "Channel URL or ID" else "RSS feed URL") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                if (youtube) {
                    if (youtubeHandle(address) != null) {
                        OutlinedTextField(apiKey, { apiKey = it }, Modifier.fillMaxWidth(),
                            label = { Text("YouTube Data API key") }, singleLine = true, enabled = !loading,
                            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                    }
                    OutlinedTextField(audioFeed, { audioFeed = it; error = null }, Modifier.fillMaxWidth(),
                        label = { Text("Creator’s audio RSS feed (optional)") }, singleLine = true, enabled = !loading,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
        confirmButton = {
            TextButton({
                loading = true
                error = null
                scope.launch {
                    try {
                        val store = model.graph.podcasts
                        val show = if (youtube) store.followYouTube(server, address, apiKey, audioFeed)
                            else store.follow(server, address)
                        close()
                        open(show)
                    } catch (failure: Exception) {
                        if (failure is CancellationException) throw failure
                        error = failure.userMessage()
                    } finally {
                        loading = false
                    }
                }
            }, enabled = address.isNotBlank() && !loading) {
                Text(if (loading) "Loading…" else "Follow")
            }
        },
    )
}

@Composable
internal fun RssPodcastScreen(model: GrooveModel, server: Server, id: String, back: () -> Unit, more: (Track) -> Unit) {
    val shows = followedPodcasts(model, server)
    val show = shows?.firstOrNull { it.id == id }
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var unfollow by remember { mutableStateOf(false) }
    var editAudio by remember { mutableStateOf(false) }
    var refreshError by remember(show?.id) { mutableStateOf<String?>(null) }
    suspend fun refresh(show: PodcastShow, showError: Boolean) {
        refreshing = true
        refreshError = null
        try {
            model.graph.podcasts.refresh(server, show)
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            refreshError = failure.userMessage()
            if (showError) model.notify(failure.userMessage())
        } finally {
            refreshing = false
        }
    }
    LaunchedEffect(server, show?.id) {
        if (show != null) refresh(show, showError = false)
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(show?.title ?: "Podcast", back) {
            if (show != null) {
                IconButton({ scope.launch { refresh(show, showError = true) } }, enabled = !refreshing) {
                    Icon(Icons.Rounded.Refresh, "Refresh episodes")
                }
                Box {
                    IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "Show options") }
                    DropdownMenu(menu, { menu = false }) {
                        if (show.youtubeChannelId != null) {
                            DropdownMenuItem({ Text("Audio RSS feed") }, { menu = false; editAudio = true })
                        }
                        DropdownMenuItem({ Text("Unfollow") }, { menu = false; unfollow = true })
                    }
                }
            }
        }
        when {
            show != null -> when {
                show.episodes.isEmpty() && refreshing -> Loading()
                show.episodes.isEmpty() && refreshError != null -> StateMessage("Couldn’t load episodes", refreshError) {
                    scope.launch { refresh(show, showError = false) }
                }
                else -> EpisodeList(model, server, show.cover, show.episodes, more)
            }
            shows == null -> Loading()
            else -> StateMessage("Show unavailable")
        }
    }
    if (editAudio && show != null) {
        var address by rememberSaveable(show.id) { mutableStateOf(show.audioFeed.orEmpty()) }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        AlertDialog(onDismissRequest = { if (!busy) editAudio = false },
            title = { Text("Creator’s audio RSS feed") },
            text = {
                OutlinedTextField(address, { address = it; error = null }, Modifier.fillMaxWidth(),
                    label = { Text("RSS feed URL") }, singleLine = true, enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    supportingText = { Text(error ?: "Leave empty to remove the audio feed.") })
            },
            dismissButton = { TextButton({ editAudio = false }, enabled = !busy) { Text("Cancel") } },
            confirmButton = {
                TextButton({
                    busy = true
                    scope.launch {
                        try {
                            model.graph.podcasts.setAudioFeed(server, show, address)
                            editAudio = false
                        } catch (failure: Exception) {
                            if (failure is CancellationException) throw failure
                            error = failure.userMessage()
                        } finally { busy = false }
                    }
                }, enabled = !busy) { Text(if (busy) "Saving…" else "Save") }
            })
    }
    if (unfollow && show != null) AlertDialog(
        onDismissRequest = { unfollow = false },
        title = { Text("Unfollow ${show.title}?") },
        dismissButton = { TextButton({ unfollow = false }) { Text("Cancel") } },
        confirmButton = {
            TextButton({
                scope.launch {
                    model.graph.podcasts.unfollow(server, show)
                    back()
                }
            }) { Text("Unfollow") }
        },
    )
}

private data class PodcastSource(val genre: String? = null, val libraryId: String? = null)
private val podcastSourcesKey = BrowseKey<List<PodcastSource>>("podcast-sources")

@Composable
fun ServerPodcastsScreen(api: Subsonic, back: () -> Unit, navigate: (String) -> Unit) {
    val (sources, retry) = loadRemote(api, podcastSourcesKey, load = {
        coroutineScope {
            val genres = async { api.genres() }
            val libraries = async { api.musicFolders() }
            genres.await().filter(::isPodcastLabel).map { PodcastSource(genre = it) } +
                libraries.await().filter { isPodcastLabel(it.second) }.map { PodcastSource(libraryId = it.first) }
        }
    })
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Podcasts on Navidrome", back)
        when (val result = sources) {
            Remote.Loading -> Loading()
            is Remote.Failed -> StateMessage("Couldn’t load server podcasts", result.message, retry)
            is Remote.Ready -> ServerPodcastCatalog(api, result.value, navigate)
        }
    }
}

@Composable
private fun ServerPodcastCatalog(api: Subsonic, sources: List<PodcastSource>, navigate: (String) -> Unit) {
    if (sources.isEmpty()) {
        StateMessage("No podcasts found", "Use a Navidrome library named Podcasts or tag episodes with the Podcast genre.")
        return
    }
    val page = loadAlbumPages(api, BrowseKey("podcast-album-pages"), sources) { offset, size ->
        val pages = coroutineScope {
            sources.map { source -> async {
                val order = if (source.genre == null) "alphabeticalByName" else "byGenre"
                api.albums(order, size, offset, source.genre, source.libraryId)
            } }.awaitAll()
        }
        AlbumPage(pages.flatten(), pages.any { it.size == size })
    }
    val shows = remember(page.albums) { page.albums.sortedBy { it.title.lowercase() } }
    LazyColumn(Modifier.fillMaxSize()) {
        items(shows, key = Album::id) { show ->
            CatalogRow(show.title, show.artist, show.cover, Icons.Rounded.Podcasts) {
                navigate("podcast-server/${show.id}")
            }
        }
        item {
            when {
                page.loading -> Loading()
                page.error != null -> StateMessage("Couldn’t load server podcasts", page.error, page.retry)
                page.hasMore -> TextButton(page.loadMore, Modifier.padding(horizontal = ScreenSide)) { Text("Show more") }
                shows.isEmpty() -> StateMessage("No podcast episodes on this server")
            }
        }
    }
}

@Composable
fun ServerPodcastScreen(model: GrooveModel, api: Subsonic, id: String, back: () -> Unit, more: (Track) -> Unit) {
    val (show, retry) = loadRemote(api, BrowseKeys.album(id), load = { api.album(id) })
    Column(Modifier.fillMaxSize()) {
        ScreenHeader((show as? Remote.Ready)?.value?.item?.title ?: "Podcast", back)
        when (val result = show) {
            Remote.Loading -> Loading()
            is Remote.Failed -> StateMessage("Couldn’t load episodes", result.message, retry)
            is Remote.Ready -> {
                val (album, tracks) = result.value
                val episodes = remember(tracks) { tracks.map { it.copy(isEpisode = true) } }
                LaunchedEffect(api.server, episodes) { model.refreshEpisodeBookmarks(api.server, episodes) }
                EpisodeList(model, api.server, album.cover, episodes, more)
            }
        }
    }
}

@Composable
private fun EpisodeList(model: GrooveModel, server: Server, cover: String?, episodes: List<Track>, more: (Track) -> Unit) {
    val store = model.graph.podcasts
    val revision by store.positionRevision.collectAsStateWithLifecycle()
    val playback by model.playback.collectAsStateWithLifecycle()
    val positions = remember(server.key, episodes, revision) { episodes.associate { it.id to store.position(server, it) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 20.dp)) {
        if (cover != null) item {
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Cover(cover, Modifier.size(156.dp), 400, fallback = Icons.Rounded.Podcasts)
            }
        }
        if (episodes.isEmpty()) item { StateMessage("No episodes yet") }
        else item { SectionHeader("Episodes", Modifier.padding(vertical = 10.dp)) }
        items(episodes.distinctBy(Track::id), key = Track::id) { episode ->
            val position = positions[episode.id] ?: 0L
            val played = position == -1L
            val detail = when {
                played -> "Played"
                position >= 1000L -> "Resume at ${formatTime(position)}"
                episode.duration > 0 -> formatTime(episode.duration * 1000L)
                else -> ""
            }
            val subtitle = if (episode.youtubeAudioId == null) detail.ifEmpty { episode.artist }
                else listOf("YouTube", detail).filter(String::isNotEmpty).joinToString(" · ")
            val current = playback.current?.id == episode.id
            TrackRow(episode, {
                if (!current) model.play(listOf(episode))
                else if (!playback.playWhenReady) model.togglePlayback()
            }, { more(episode) }, modifier = if (played) Modifier.alpha(0.86f) else Modifier,
                active = current, subtitle = subtitle)
        }
    }
}
