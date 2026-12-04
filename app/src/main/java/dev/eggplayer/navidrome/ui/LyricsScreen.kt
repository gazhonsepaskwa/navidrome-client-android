package dev.eggplayer.navidrome.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.eggplayer.navidrome.data.BrowseKeys
import dev.eggplayer.navidrome.data.Lyrics
import dev.eggplayer.navidrome.data.Subsonic
import dev.eggplayer.navidrome.data.Track
import dev.eggplayer.navidrome.data.asSidecar
import dev.eggplayer.navidrome.data.estimateLyrics
import dev.eggplayer.navidrome.data.parseLyrics
import dev.eggplayer.navidrome.data.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.abs

private const val LyricTransitionMillis = 420

@Composable
internal fun LyricsScreen(model: EggPlayerModel, api: Subsonic, playback: Playback, back: () -> Unit) {
    val track = playback.current
    val colors = MaterialTheme.colorScheme
    val backdrop = if (LocalInk.current) Modifier.background(colors.background) else
        Modifier.background(Brush.verticalGradient(listOf(colors.surfaceContainer, colors.background, colors.background)))
    FullScreen(backdrop) {
        if (track == null) {
            ScreenHeader("Lyrics", back)
            StateMessage("Nothing is playing")
        } else LyricsContent(model, api, track, playback, back)
    }
}

@Composable
internal fun LyricsPanel(model: EggPlayerModel, api: Subsonic, track: Track, playback: Playback,
    showOptions: Boolean, dismissOptions: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        LyricsContent(model, api, track, playback, back = null, showOptions, dismissOptions)
    }
}

@Composable
private fun LyricsContent(model: EggPlayerModel, api: Subsonic, track: Track, playback: Playback, back: (() -> Unit)?,
    showOptions: Boolean = false, dismissOptions: () -> Unit = {}) {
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

    key(api.server.key, track.id) {
        TrackLyrics(model, api, track, playback, back, showOptions, dismissOptions) { filename ->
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

@Composable
private fun TrackLyrics(model: EggPlayerModel, api: Subsonic, track: Track, playback: Playback, back: (() -> Unit)?,
    showOptions: Boolean, dismissOptions: () -> Unit,
    export: (String) -> Unit) {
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
    var options by remember { mutableStateOf(false) }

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

    fun searchLyrics() = work("Searching for lyrics…") {
        val result = model.graph.lyricsSearch.find(track, duration)
        when {
            result == null -> notice = "No matching lyrics found."
            lyrics != null && !result.synced -> notice = "No synced lyrics found."
            else -> {
                save(result)
                model.notify("Lyrics saved on this device.")
            }
        }
    }

    fun openPaste() {
        draft = ""
        draftError = false
        paste = true
    }

    val menuItems: @Composable (() -> Unit) -> Unit = { dismiss ->
        val enabled = busy == null
        if (lyrics?.synced != true || lyrics.estimated) DropdownMenuItem({ Text("Search lyrics") }, {
            dismiss()
            searchLyrics()
        }, enabled = enabled)
        DropdownMenuItem({ Text("Paste lyrics") }, {
            dismiss()
            openPaste()
        }, enabled = enabled)
        if (lyrics != null) {
            if (!lyrics.synced && duration > 0) DropdownMenuItem({ Text("Estimate timing") }, {
                dismiss()
                work("Estimating timing…") { save(estimateLyrics(lyrics, duration)) }
            }, enabled = enabled)
            if (lyrics.estimated) DropdownMenuItem({ Text("Remove estimates") }, {
                dismiss()
                work("Saving lyrics…") { save(Lyrics(lyrics.lines.map { it.copy(startMs = null) }, synced = false)) }
            }, enabled = enabled)
            DropdownMenuItem({ Text("Save for Navidrome") }, {
                dismiss()
                exportHelp = true
            }, enabled = enabled)
        }
    }
    if (back != null) {
        ScreenHeader("Lyrics", back) {
            if (lyrics != null) Box {
                IconButton({ options = true }, enabled = busy == null) {
                    Icon(Icons.Rounded.MoreVert, "Lyrics options")
                }
                DropdownMenu(options, { options = false }) { menuItems { options = false } }
            }
        }
        LyricsTrackCard(track, lyrics?.estimated == true)
    } else if (lyrics?.estimated == true) {
        Text("Estimated timing", Modifier.padding(horizontal = ScreenSide, vertical = 6.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
    }
    if (showOptions) {
        AlertDialog(
            onDismissRequest = dismissOptions,
            title = { Text("Lyrics options") },
            text = { Column { menuItems(dismissOptions) } },
            confirmButton = { TextButton(dismissOptions) { Text("Close") } },
        )
    }
    if (lyrics != null) {
        (busy ?: notice)?.let { message ->
            Text(message, Modifier.padding(horizontal = ScreenSide, vertical = 6.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LyricLines(model, playback, lyrics, inArtwork = back == null)
    } else {
        LyricsEmptyState(initial, busy, notice, ::searchLyrics, ::openPaste, retry)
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
                    model.notify("Lyrics saved on this device.")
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
private fun LyricsTrackCard(track: Track, estimated: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth().padding(horizontal = ScreenSide, vertical = 6.dp),
        shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerHigh,
        border = if (LocalInk.current) BorderStroke(1.dp, colors.outline) else null) {
        Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Cover(track.cover, Modifier.size(48.dp), 160, RoundedCornerShape(9.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(track.title, style = MaterialTheme.typography.titleMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(track.artist, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (estimated) Text("Estimated timing", style = MaterialTheme.typography.labelSmall, color = colors.primary)
            }
        }
    }
}

@Composable
private fun LyricsEmptyState(initial: Remote<Lyrics>, busy: String?, notice: String?, search: () -> Unit,
    paste: () -> Unit, retry: () -> Unit) {
    val title = busy ?: when (initial) {
        Remote.Loading -> "Looking for server lyrics…"
        is Remote.Failed -> "Couldn’t load server lyrics"
        is Remote.Ready -> notice ?: "No lyrics for this track"
    }
    val detail = (initial as? Remote.Failed)?.let { notice ?: it.message }
    Box(Modifier.fillMaxSize().padding(horizontal = ScreenSide), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 380.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            if (detail != null && busy == null) Text(detail, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                Button(search, enabled = busy == null) { Text("Search lyrics") }
                TextButton(paste, enabled = busy == null) { Text("Paste lyrics") }
            }
            if (initial is Remote.Failed && busy == null) TextButton(retry) { Text("Retry server") }
        }
    }
}

@Composable
private fun LyricLines(model: EggPlayerModel, playback: Playback, lyrics: Lyrics, inArtwork: Boolean) {
    val ink = LocalInk.current
    val list = rememberLazyListState()
    val colors = MaterialTheme.colorScheme
    val timed = lyrics.synced
    val centered = inArtwork && timed
    val position = livePosition(model, playback, intervalMs = if (centered) 80 else 450, tick = timed)
    var previousLyric by remember(lyrics, centered) { mutableIntStateOf(-1) }
    val current by remember(lyrics, position, timed) {
        derivedStateOf {
            if (timed) lyrics.lines.indexOfLast { it.startMs?.let { start -> start <= position.value } == true }
            else -1
        }
    }
    LaunchedEffect(lyrics, current, centered, ink) {
        val previous = previousLyric
        previousLyric = current
        if (current < 0) return@LaunchedEffect

        if (centered) {
            val alreadyVisible = list.layoutInfo.visibleItemsInfo.any { it.index == current }
            if (!alreadyVisible) list.scrollToItem(current)

            val layout = list.layoutInfo
            val line = layout.visibleItemsInfo.firstOrNull { it.index == current } ?: return@LaunchedEffect
            val viewportCenter = (layout.viewportStartOffset + layout.viewportEndOffset) / 2f
            val distance = line.offset + line.size / 2f - viewportCenter
            if (alreadyVisible && playback.playing && previous >= 0 && abs(current - previous) <= 2) {
                list.animateScrollBy(distance, tween(LyricTransitionMillis, easing = FastOutSlowInEasing))
            } else {
                list.scrollBy(distance)
            }
        } else {
            val target = (current - 1).coerceAtLeast(0)
            if (ink || previous < 0 || !playback.playing || abs(list.firstVisibleItemIndex - target) > 3) list.scrollToItem(target)
            else list.animateScrollToItem(target)
        }
    }
    val style = MaterialTheme.typography.titleLarge.copy(fontSize = if (timed) 26.sp else 23.sp,
        lineHeight = if (timed) 34.sp else 31.sp, fontWeight = FontWeight.Bold)
    val muted = lerp(colors.onSurface, Color.Gray, 0.7f)
    val edges = if (centered && !ink) Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            drawRect(Brush.verticalGradient(0f to Color.Transparent, 0.08f to Color.Black,
                0.92f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
        } else Modifier
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val lead = if (centered) maxHeight * 0.5f else 13.dp
        val tail = if (centered) lead else 32.dp
        LazyColumn(Modifier.fillMaxSize().then(edges), state = list,
            contentPadding = PaddingValues(start = ScreenSide, end = ScreenSide, top = lead, bottom = tail),
            verticalArrangement = Arrangement.spacedBy(if (centered) 12.dp else 8.dp)) {
            itemsIndexed(lyrics.lines) { index, line ->
                val active = index == current
                val foreground = when {
                    active -> colors.primary
                    centered && current >= 0 -> muted.copy(alpha = if (abs(index - current) == 1) 1f else 0.84f)
                    index < current -> colors.onSurfaceVariant.copy(alpha = 0.64f)
                    timed && current >= 0 -> colors.onSurfaceVariant
                    else -> colors.onSurface
                }
                val start = line.startMs
                val seek = if (start != null && line.text.isNotBlank()) {
                    Modifier.clickable(role = Role.Button, onClickLabel = "Seek to lyric") { model.seek(start) }
                } else Modifier
                val cue = if (active) Modifier.semantics { stateDescription = "Current lyric" } else Modifier
                Row(Modifier.fillMaxWidth().then(seek).then(cue).padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (centered) {
                        if (ink) {
                            Text(line.text, Modifier.weight(1f), style = style, color = foreground, textAlign = TextAlign.Center)
                        } else {
                            val color by animateColorAsState(foreground,
                                tween(LyricTransitionMillis, easing = FastOutSlowInEasing), label = "Lyric emphasis")
                            val scale by animateFloatAsState(if (active || current < 0) 1f else 0.9f,
                                tween(LyricTransitionMillis, easing = FastOutSlowInEasing), label = "Lyric size")
                            Text(line.text, Modifier.weight(1f).graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                            }, style = style, color = color, textAlign = TextAlign.Center)
                        }
                    } else {
                        if (timed) Box(Modifier.padding(top = 4.dp).size(width = 3.dp, height = 26.dp)
                            .background(if (active) colors.primary else Color.Transparent, RoundedCornerShape(2.dp)))
                        Text(line.text, Modifier.weight(1f), style = style, color = foreground)
                    }
                }
            }
        }
    }
}
