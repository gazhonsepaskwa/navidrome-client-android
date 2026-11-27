package dev.groove.navidrome.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.groove.navidrome.data.BrowseKeys
import dev.groove.navidrome.data.Lyrics
import dev.groove.navidrome.data.Subsonic
import dev.groove.navidrome.data.Track
import dev.groove.navidrome.data.asSidecar
import dev.groove.navidrome.data.estimateLyrics
import dev.groove.navidrome.data.parseLyrics
import dev.groove.navidrome.data.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
internal fun LyricsScreen(model: GrooveModel, api: Subsonic, playback: Playback, back: () -> Unit) {
    val track = playback.current
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var exportingTrack by rememberSaveable(api.server.key) { mutableStateOf<String?>(null) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val id = exportingTrack
        exportingTrack = null
        if (uri != null && id != null) scope.launch {
            try {
                val lyrics = model.graph.lyricsStore.load(api.server, id) ?: throw IOException("Lyrics are unavailable")
                withContext(Dispatchers.IO) {
                    val output = resolver.openOutputStream(uri) ?: throw IOException("Couldn’t open lyrics file")
                    output.use { it.write(lyrics.asSidecar().encodeToByteArray()) }
                }
                model.notify("Lyrics file saved.")
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                model.notify("Couldn’t save the lyrics file.")
            }
        }
    }

    FullScreen {
        ScreenHeader("Lyrics", back)
        if (track == null) StateMessage("Nothing is playing")
        else key(api.server.key, track.id) {
            TrackLyrics(model, api, track, playback) { filename ->
                exportingTrack = track.id
                try {
                    filePicker.launch(filename)
                } catch (_: ActivityNotFoundException) {
                    exportingTrack = null
                    model.notify("No file picker is available.")
                }
            }
        }
    }
}

@Composable
private fun TrackLyrics(model: GrooveModel, api: Subsonic, track: Track, playback: Playback, export: (String) -> Unit) {
    val store = model.graph.lyricsStore
    val (initial, retry) = loadRemote(api, BrowseKeys.lyrics(track), load = {
        store.load(api.server, track.id) ?: store.cache(api.server, track.id, api.lyrics(track))
    })
    var replacement by remember { mutableStateOf<Lyrics?>(null) }
    val lyrics = (replacement ?: (initial as? Remote.Ready)?.value)?.takeIf { it.lines.isNotEmpty() }
    val duration = playback.duration.takeIf { it > 0 } ?: (track.duration * 1000L)
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var paste by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable { mutableStateOf("") }
    var draftError by rememberSaveable { mutableStateOf(false) }
    var exportHelp by rememberSaveable { mutableStateOf(false) }

    suspend fun save(value: Lyrics) {
        store.save(api.server, track.id, value)
        replacement = value
    }

    fun work(label: String, action: suspend () -> Unit) {
        if (busy != null) return
        busy = label
        notice = null
        scope.launch {
            try {
                action()
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                notice = failure.userMessage()
            } finally {
                busy = null
            }
        }
    }

    TextRows(track.title, track.artist, Modifier.padding(horizontal = ScreenSide, vertical = 6.dp))
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = ScreenSide),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (lyrics == null || !lyrics.synced || lyrics.estimated) {
            Button({
                work("Searching for lyrics…") {
                    val result = model.graph.lyricsSearch.find(track, duration)
                    when {
                        result == null -> notice = "No matching lyrics found."
                        lyrics != null && !result.synced -> notice = "No synced lyrics found."
                        else -> { save(result); notice = "Lyrics saved on this device." }
                    }
                }
            }, enabled = busy == null) { Text("Search lyrics") }
        }
        TextButton({
            draft = ""
            draftError = false
            paste = true
        }, enabled = busy == null) { Text("Paste lyrics") }
        if (lyrics != null) {
            if (!lyrics.synced && duration > 0) TextButton({
                work("Estimating timing…") { save(estimateLyrics(lyrics, duration)) }
            }, enabled = busy == null) { Text("Estimate timing") }
            if (lyrics.estimated) TextButton({
                work("Saving lyrics…") { save(Lyrics(lyrics.lines.map { it.copy(startMs = null) }, synced = false)) }
            }, enabled = busy == null) { Text("Remove estimates") }
            TextButton({ exportHelp = true }, enabled = busy == null) { Text("Save for Navidrome") }
        }
    }
    listOfNotNull(busy ?: notice, if (lyrics?.estimated == true) "Estimated timing" else null).forEach { message ->
        Text(message, Modifier.padding(horizontal = ScreenSide, vertical = 5.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (lyrics != null) {
        LyricLines(model, playback, lyrics)
    } else if (busy == null) {
        when (initial) {
            Remote.Loading -> Loading()
            is Remote.Failed -> StateMessage("Couldn’t load server lyrics", initial.message, retry)
            is Remote.Ready -> StateMessage("No lyrics for this track")
        }
    }

    if (paste) AlertDialog(
        onDismissRequest = { if (busy == null) paste = false },
        title = { Text("Paste lyrics") },
        text = {
            OutlinedTextField(draft, { draft = it; draftError = false }, Modifier.fillMaxWidth(), minLines = 5, maxLines = 9,
                enabled = busy == null, label = { Text("Plain text or timed LRC") }, isError = draftError,
                supportingText = if (draftError) ({ Text("Enter at least one lyric line.") }) else null)
        },
        confirmButton = {
            TextButton({
                work("Saving lyrics…") {
                    val value = withContext(Dispatchers.Default) { parseLyrics(draft) }
                    if (value.lines.isEmpty()) {
                        draftError = true
                        return@work
                    }
                    save(value)
                    paste = false
                    notice = "Lyrics saved on this device."
                }
            }, enabled = draft.isNotBlank() && busy == null) { Text("Save lyrics") }
        },
        dismissButton = { TextButton({ paste = false }, enabled = busy == null) { Text("Cancel") } },
    )

    if (exportHelp && lyrics != null) {
        val extension = if (lyrics.synced) "lrc" else "txt"
        AlertDialog(
            onDismissRequest = { exportHelp = false },
            title = { Text("Save for Navidrome") },
            text = { Text("In the file picker, choose the folder containing the audio file on your music share. " +
                "Use the same base name as the audio file and the .$extension extension.") },
            confirmButton = { TextButton({
                exportHelp = false
                val name = track.title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").trim().ifBlank { "lyrics" }
                export("$name.$extension")
            }) { Text("Choose location") } },
            dismissButton = { TextButton({ exportHelp = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun LyricLines(model: GrooveModel, playback: Playback, lyrics: Lyrics) {
    val ink = LocalInk.current
    val list = rememberLazyListState()
    val position = livePosition(model, playback, tick = lyrics.synced && !ink)
    val current by remember(lyrics, position, ink) {
        derivedStateOf {
            if (lyrics.synced && !ink) lyrics.lines.indexOfLast { it.startMs?.let { start -> start <= position.value } == true }
            else -1
        }
    }
    if (current >= 0) LaunchedEffect(current) { list.scrollToItem(current) }
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(horizontal = ScreenSide, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp)) {
        itemsIndexed(lyrics.lines) { index, line ->
            val foreground = if (index == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
            val style = if (index == current) MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black)
                else MaterialTheme.typography.titleLarge
            val start = line.startMs
            if (start != null && line.text.isNotBlank()) TextButton({ model.seek(start) },
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 5.dp)) {
                Text(line.text, style = style, color = foreground)
            } else Text(line.text, style = style, color = foreground)
        }
    }
}
