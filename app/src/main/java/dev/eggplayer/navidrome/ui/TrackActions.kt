package dev.eggplayer.navidrome.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.eggplayer.navidrome.data.Server
import dev.eggplayer.navidrome.data.BrowseKeys
import dev.eggplayer.navidrome.data.Track

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackActions(model: EggPlayerModel, selection: TrackMenu, close: () -> Unit, navigate: (String) -> Unit,
    download: (Track) -> Unit, addToPlaylist: (Track) -> Unit) {
    val track = selection.track
    val overrides by model.stars.collectAsStateWithLifecycle()
    val downloads by model.downloads.collectAsStateWithLifecycle()
    val starred = overrides["id:${track.id}"] ?: track.starred
    val activeServer = LocalServer.current
    val online = LocalPlaybackAvailability.current.online
    val downloaded = downloads["${activeServer?.key}:${track.id}"]?.complete == true
    ModalBottomSheet(close, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        LazyColumn {
            item {
                TextRows(track.title, track.artist, Modifier.padding(horizontal = ScreenSide, vertical = 12.dp))
                HorizontalDivider()
            }
            if (track.onNavidrome && online) item {
                MenuAction(if (starred) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    if (starred) "Remove from favorites" else "Add to favorites") {
                    close()
                    model.favorite("id", track.id, !starred)
                }
            }
            item { MenuAction(Icons.Rounded.SkipNext, "Play next") { close(); model.enqueue(listOf(track), next = true) } }
            item { MenuAction(Icons.AutoMirrored.Rounded.QueueMusic, "Add to queue") { close(); model.enqueue(listOf(track)) } }
            if (!track.isEpisode && online) item {
                MenuAction(Icons.Rounded.Radio, "Start track radio") {
                    close()
                    model.playRadio(track)
                }
            }
            if (track.onNavidrome) {
                item {
                    MenuAction(Icons.Rounded.Info, "Track details and rating") {
                        close()
                        navigate("track/${track.id}")
                    }
                }
                if (online) item {
                    MenuAction(Icons.AutoMirrored.Rounded.PlaylistAdd, "Add to playlist") { close(); addToPlaylist(track) }
                }
            }
            if ((online && track.canDownload) || downloaded) item {
                if (downloaded) MenuAction(Icons.Rounded.Delete, "Remove download") { close(); model.removeOffline(track) }
                else MenuAction(Icons.Rounded.Download, "Download") { close(); download(track) }
            }
            track.albumId?.let { item { MenuAction(Icons.Rounded.Album, "Go to album") { close(); navigate("album/$it") } } }
            track.artistId?.let { item { MenuAction(Icons.Rounded.Person, "Go to artist") { close(); navigate("artist/$it") } } }
            if (online && selection.playlistId != null && selection.playlistIndex != null) item {
                MenuAction(Icons.Rounded.Delete, "Remove from playlist") {
                    close()
                    model.action {
                        val current = playlist(selection.playlistId).tracks.getOrNull(selection.playlistIndex)
                        if (current?.id == track.id) removeFromPlaylist(selection.playlistId, selection.playlistIndex)
                        else model.notify("The playlist changed. Check the updated track list.")
                        model.refresh()
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuAction(icon: ImageVector, label: String, action: () -> Unit) {
    ListItem(headlineContent = { Text(label) }, leadingContent = { Icon(icon, null) },
        modifier = Modifier.clickable(role = Role.Button, onClick = action),
        colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
}

@Composable
fun AddToPlaylistDialog(model: EggPlayerModel, server: Server, track: Track, close: () -> Unit) {
    val api = remember(server) { model.graph.api(server) }
    var create by remember { mutableStateOf(false) }
    if (create) {
        NameDialog("New playlist", "", close) { name ->
            close()
            model.action { createPlaylist(name, listOf(track.id)); model.refresh(); model.notify("Playlist created") }
        }
    } else AlertDialog(onDismissRequest = close, title = { Text("Add to playlist") },
        text = {
            RemoteContent(api, BrowseKeys.playlists, load = { api.playlists() }) { allPlaylists ->
                val playlists = remember(allPlaylists, server.user) { allPlaylists.filter { it.owner == server.user } }
                if (playlists.isEmpty()) Text("You don’t have any playlists yet.")
                else LazyColumn(Modifier.heightIn(max = 310.dp)) {
                    items(playlists.distinctBy { it.id }, key = { it.id }) { playlist ->
                        Text(playlist.name, Modifier.fillMaxWidth().clickable {
                            close()
                            model.action {
                                addToPlaylist(playlist.id, listOf(track.id))
                                model.refresh()
                                model.notify("Added to ${playlist.name}")
                            }
                        }.padding(vertical = 12.dp))
                    }
                }
            }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
        confirmButton = { TextButton({ create = true }) { Text("New playlist") } })
}
