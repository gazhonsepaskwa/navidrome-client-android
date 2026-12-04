package dev.eggplayer.navidrome.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.eggplayer.navidrome.data.Album
import dev.eggplayer.navidrome.data.BrowseKeys
import dev.eggplayer.navidrome.data.Server
import dev.eggplayer.navidrome.data.Subsonic
import dev.eggplayer.navidrome.data.Track
import java.io.IOException
import java.text.DateFormat
import java.text.NumberFormat
import java.time.Instant
import java.util.Date

@Composable
fun ListeningStatsScreen(model: EggPlayerModel, api: Subsonic, back: () -> Unit,
    navigate: (String) -> Unit, more: (Track) -> Unit) {
    var refresh by remember { mutableIntStateOf(0) }
    val (topAlbums, retryTop) = loadRemote(api, BrowseKeys.shelf("frequent"), refresh, load = { api.albums("frequent", 12) })
    val (recentAlbums, retryRecent) = loadRemote(api, BrowseKeys.shelf("recent"), refresh, load = { api.albums("recent", 12) })
    val analysis by model.catalogScan.collectAsStateWithLifecycle()
    val preferences by model.preferences.collectAsStateWithLifecycle()
    val pending by remember(api.server.key) { model.graph.scrobbles.pending(api.server) }
        .collectAsStateWithLifecycle(initialValue = 0)
    LaunchedEffect(api.server.key) {
        var wasSyncing = false
        snapshotFlow { pending > 0 }.collect { syncing ->
            if (wasSyncing && !syncing) refresh++
            wasSyncing = syncing
        }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Listening stats", back) {
            IconButton({ refresh++ }) { Icon(Icons.Rounded.Refresh, "Refresh server albums") }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 18.dp)) {
            if (pending > 0 || !preferences.scrobble) {
                item("scrobble-sync") {
                    val waiting = if (pending == 1) "1 play waiting to sync" else "${countLabel(pending)} plays waiting to sync"
                    val status = when {
                        preferences.scrobble -> waiting
                        pending > 0 -> "Play reporting paused · $waiting"
                        else -> "Play reporting is off"
                    }
                    Text(status, Modifier.padding(horizontal = ScreenSide, vertical = 8.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item("stats-overview") {
                Surface(
                    Modifier.fillMaxWidth().padding(horizontal = ScreenSide, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val result = analysis
                        when (result) {
                            CatalogScan.Idle -> {
                                Text("Track and artist totals", style = MaterialTheme.typography.titleLarge)
                                Text("Read the play counts for music in your Navidrome library.")
                                Button(model::scanCatalog) { Text("Analyze server library") }
                            }
                            is CatalogScan.Running -> {
                                Text("Analyzing server library", style = MaterialTheme.typography.titleLarge)
                                Text("${countLabel(result.scanned)} tracks scanned")
                                TextButton(model::cancelCatalogScan) { Text("Cancel analysis") }
                            }
                            is CatalogScan.Ready -> {
                                Text(countLabel(result.stats.plays), style = MaterialTheme.typography.headlineLarge)
                                Text("Recorded plays across ${countLabel(result.stats.tracksWithPlays)} tracks")
                                Text("${countLabel(result.stats.scanned)} server tracks scanned",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                TextButton(model::scanCatalog) { Text("Run analysis again") }
                            }
                            is CatalogScan.Failed -> {
                                Text(result.message)
                                TextButton(model::scanCatalog) { Text("Retry analysis") }
                            }
                        }
                    }
                }
            }
            val ready = analysis as? CatalogScan.Ready
            val tracks = ready?.stats?.topTracks.orEmpty()
            if (tracks.isNotEmpty()) {
                item("top-tracks") { SectionHeader("Top tracks", Modifier.padding(vertical = 8.dp)) }
                itemsIndexed(tracks, key = { _, track -> "rank:${track.id}" }) { index, track ->
                    TrackRow(track, { model.play(tracks, index) }, { more(track) },
                        subtitle = "${track.artist} · ${playsLabel(track.playCount ?: 0)}", index = index + 1,
                        onPlayNext = { model.enqueue(listOf(track), next = true) })
                }
            }
            val artists = ready?.stats?.topArtists.orEmpty()
            if (artists.isNotEmpty()) {
                item("top-artists") { SectionHeader("Top artists", Modifier.padding(vertical = 8.dp)) }
                itemsIndexed(artists) { index, artist ->
                    val id = artist.id
                    if (id != null) CatalogRow("${index + 1}. ${artist.name}", playsLabel(artist.count), null,
                        Icons.Rounded.Person) { navigate("artist/$id") }
                    else TextRows("${index + 1}. ${artist.name}", playsLabel(artist.count),
                        Modifier.padding(horizontal = ScreenSide, vertical = 10.dp))
                }
            }
            statAlbums("Most-played albums", topAlbums, retryTop, navigate) { album ->
                album.playCount?.let(::playsLabel) ?: "Ranked by Navidrome"
            }
            statAlbums("Recently played albums", recentAlbums, retryRecent, navigate) { album ->
                album.played?.let(::timestampLabel).orEmpty()
            }
        }
    }
}

private fun LazyListScope.statAlbums(title: String, result: Remote<List<Album>>, retry: () -> Unit,
    open: (String) -> Unit, stat: (Album) -> String) {
    item("$title-heading") { SectionHeader(title, Modifier.padding(vertical = 8.dp)) }
    when (result) {
        Remote.Loading -> item("$title-loading") { Loading() }
        is Remote.Failed -> item("$title-error") { StateMessage("Couldn’t load albums", result.message, retry) }
        is Remote.Ready -> {
            val albums = result.value.take(10).distinctBy(Album::id)
            if (albums.isEmpty()) item("$title-empty") { StateMessage("No album plays recorded") }
            items(albums, key = { "$title:${it.id}" }) { album ->
                CatalogRow(album.title, listOf(album.artist, stat(album)).filter(String::isNotBlank).joinToString(" · "),
                    album.cover, Icons.Rounded.Album) { open("album/${album.id}") }
            }
        }
    }
}

@Composable
fun RecentTracksScreen(model: EggPlayerModel, server: Server, back: () -> Unit, more: (Track) -> Unit) {
    val updated by model.history.revision.collectAsStateWithLifecycle()
    val entries = remember(server.key, updated) { model.history.tracks(server) }
    val tracks = remember(entries) { entries.map { it.track } }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Recently played tracks", back)
        if (tracks.isEmpty()) StateMessage("No tracks played on this device yet")
        else LazyColumn(Modifier.fillMaxSize()) {
            item {
                Text("On this device", Modifier.padding(horizontal = ScreenSide, vertical = 7.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            itemsIndexed(entries, key = { _, item -> item.track.id }) { index, item ->
                TrackRow(item.track, { model.play(tracks, index) }, { more(item.track) },
                    subtitle = "${item.track.artist} · ${dateLabel(item.time)}",
                    onPlayNext = { model.enqueue(listOf(item.track), next = true) })
            }
        }
    }
}

@Composable
fun TrackDetailsScreen(model: EggPlayerModel, api: Subsonic, id: String, back: () -> Unit) {
    val revision by model.revision.collectAsStateWithLifecycle()
    val online = LocalPlaybackAvailability.current.online
    val trackKey = BrowseKeys.song(id)
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Track details", back)
        RemoteContent(api, trackKey, revision, load = {
            try {
                api.song(id)
            } catch (error: IOException) {
                if (api.server.browseCache.entry(trackKey).value.value != null) throw error
                model.downloads.value["${api.server.key}:$id"]?.track
                    ?: model.history.tracks(api.server).firstOrNull { it.track.id == id }?.track ?: throw error
            }
        }) { track ->
            var rate by remember { mutableStateOf(false) }
            val format = track.format
            LazyColumn(contentPadding = PaddingValues(horizontal = ScreenSide, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Cover(track.cover, Modifier.size(64.dp), 320)
                        TextRows(track.title, track.artist, Modifier.weight(1f))
                    }
                }
                item {
                    OutlinedButton({ rate = true }, enabled = online) {
                        Icon(Icons.Rounded.StarBorder, null, Modifier.padding(end = 6.dp))
                        Text(track.rating?.takeIf { it > 0 }?.let { "Your rating · $it of 5" } ?: "Rate track")
                    }
                }
                val information = listOfNotNull(
                    track.album.takeIf(String::isNotBlank)?.let { "Album" to it },
                    track.genre?.let { "Genre" to it },
                    "Duration" to formatTime(track.duration * 1000L),
                    format.codec?.let { "Source format" to it.uppercase() },
                    format.bitrate?.let { "Source bitrate" to "${countLabel(it)} kbps" },
                    format.bitDepth?.let { "Bit depth" to "$it bit" },
                    format.sampleRate?.let { "Sample rate" to "${countLabel(it)} Hz" },
                    format.channels?.let { "Channels" to it.toString() },
                    track.playCount?.let { "Server play count" to countLabel(it) },
                    track.played?.let { "Last played on server" to timestampLabel(it) },
                )
                items(information) { (label, value) ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextRows(label, value)
                        HorizontalDivider()
                    }
                }
            }
            if (rate) RatingDialog(track.rating ?: 0, { rate = false }) { selected ->
                rate = false
                model.action {
                    rate(track.id, selected)
                    model.refresh()
                    model.notify(if (selected == 0) "Rating removed" else "Rating saved")
                }
            }
        }
    }
}

@Composable
private fun RatingDialog(current: Int, close: () -> Unit, save: (Int) -> Unit) {
    var selected by remember { mutableIntStateOf(current) }
    AlertDialog(onDismissRequest = close, title = { Text("Rate track") },
        text = {
            Column {
                Row {
                    for (rating in 1..5) IconButton({ selected = rating }) {
                        Icon(if (rating <= selected) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                            "$rating of 5", tint = MaterialTheme.colorScheme.primary)
                    }
                }
                TextButton({ selected = 0 }) { Text("Remove rating") }
            }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
        confirmButton = { TextButton({ save(selected) }) { Text("Save rating") } },
    )
}

private fun dateLabel(time: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(time))
private fun timestampLabel(value: String): String =
    runCatching { dateLabel(Instant.parse(value).toEpochMilli()) }.getOrDefault(value)

internal fun playsLabel(count: Long) = "${countLabel(count)} ${if (count == 1L) "play" else "plays"}"
private fun countLabel(count: Number): String = NumberFormat.getIntegerInstance().format(count)
