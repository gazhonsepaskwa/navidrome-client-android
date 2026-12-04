package dev.eggplayer.navidrome.ui

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Forward30
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import dev.eggplayer.navidrome.data.Subsonic
import dev.eggplayer.navidrome.data.Track
import dev.eggplayer.navidrome.media.SleepTimer
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerScreen(model: EggPlayerModel, api: Subsonic, playback: Playback, back: () -> Unit,
    navigate: (String) -> Unit, more: (Track) -> Unit,
    showLyrics: Boolean, onShowLyricsChange: (Boolean) -> Unit) {
    val track = playback.current
    val preferences by model.preferences.collectAsStateWithLifecycle()
    val timer by model.sleepTimer.collectAsStateWithLifecycle()
    var showTimer by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }
    var showPitch by remember { mutableStateOf(false) }
    var showLyricsOptions by remember(track?.id) { mutableStateOf(false) }
    val lyricsVisible = showLyrics && track?.isEpisode == false
    val colors = MaterialTheme.colorScheme
    val background = if (LocalInk.current) Modifier.background(colors.background) else
        Modifier.background(Brush.verticalGradient(listOf(colors.surfaceContainerHigh, colors.background)))
    FullScreen(background) {
        ScreenHeader("Now playing", back) {
            if (track != null) IconButton({ more(track) }) { Icon(Icons.Rounded.MoreVert, "Track options") }
        }
        if (track == null) StateMessage("Nothing is playing", "Choose a track from your library.")
        else Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = ScreenSide, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(17.dp)) {
                NowPlayingArtwork(model, api, track, playback, lyricsVisible, showLyricsOptions,
                    onOpenLyrics = { onShowLyricsChange(true) }) {
                    showLyricsOptions = false
                }
                val stars by model.stars.collectAsStateWithLifecycle()
                val starred = stars["id:${track.id}"] ?: track.starred
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(track.title, style = MaterialTheme.typography.headlineMedium)
                        val artistId = track.artistId
                        if (artistId == null) {
                            Text(track.artist, Modifier.padding(top = 4.dp), color = colors.onSurfaceVariant)
                        } else {
                            Text(
                                track.artist,
                                Modifier.clickable(role = Role.Button, onClickLabel = "Go to artist") {
                                    navigate("artist/$artistId")
                                }.padding(top = 4.dp),
                                color = colors.primary,
                                textDecoration = TextDecoration.Underline,
                            )
                        }
                    }
                    if (track.onNavidrome) IconButton({ model.favorite("id", track.id, !starred) }) {
                        Icon(if (starred) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            if (starred) "Remove from favorites" else "Add to favorites",
                            tint = if (starred) colors.primary else colors.onSurface)
                    }
                }
                Timeline(model, playback)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    IconButton(model::shuffle) {
                        Icon(Icons.Rounded.Shuffle, if (playback.shuffle) "Turn shuffle off" else "Turn shuffle on",
                            tint = if (playback.shuffle) colors.primary else colors.onSurfaceVariant)
                    }
                    if (track.isEpisode) IconButton({ model.seek((model.position() - 10_000L).coerceAtLeast(0L)) }) {
                        Icon(Icons.Rounded.Replay10, "Back 10 seconds", Modifier.size(33.dp))
                    } else IconButton(model::previous) {
                        Icon(Icons.Rounded.SkipPrevious, "Previous track", Modifier.size(33.dp))
                    }
                    FilledIconButton(model::togglePlayback, Modifier.size(69.dp)) {
                        PlayPauseIcon(playback.playWhenReady, size = 36.dp)
                    }
                    if (track.isEpisode) IconButton({ model.seek(model.position() + 30_000L) }) {
                        Icon(Icons.Rounded.Forward30, "Forward 30 seconds", Modifier.size(33.dp))
                    } else IconButton(model::next) { Icon(Icons.Rounded.SkipNext, "Next track", Modifier.size(33.dp)) }
                    IconButton(model::repeat) {
                        val repeatOne = playback.repeat == Player.REPEAT_MODE_ONE
                        val repeatAll = playback.repeat == Player.REPEAT_MODE_ALL
                        val description = when {
                            repeatOne -> "Repeat one"
                            repeatAll -> "Repeat all"
                            else -> "Repeat off"
                        }
                        Icon(if (repeatOne) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, description,
                            tint = if (repeatOne || repeatAll) colors.primary else colors.onSurfaceVariant)
                    }
                }
                Column {
                    val centeredChips = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = centeredChips) {
                        if (!track.isEpisode) LyricsChip(lyricsVisible, { onShowLyricsChange(!showLyrics) }) {
                            onShowLyricsChange(true)
                            showLyricsOptions = true
                        }
                        FilterChip(false, { navigate("queue") }, { Text("Queue") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, Modifier.size(18.dp)) })
                        FilterChip(timer != SleepTimer.Off, { showTimer = true }, { Text("Sleep") },
                            leadingIcon = { Icon(Icons.Rounded.Bedtime, "Sleep timer", Modifier.size(18.dp)) })
                    }
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = centeredChips) {
                        FilterChip(preferences.speed != 1f, { showSpeed = true }, { Text(speedLabel(preferences.speed)) })
                        FilterChip(preferences.pitchSemitones != 0, { showPitch = true }, {
                            Text(if (preferences.pitchSemitones == 0) "Pitch" else "Pitch ${signedPitch(preferences.pitchSemitones)}")
                        })
                    }
                }
            }
        }
    }
    if (showTimer) SleepTimerDialog(model, timer) { showTimer = false }
    if (showPitch) PitchDialog(preferences.pitchSemitones, model::setPitch) { showPitch = false }
    if (showSpeed) AlertDialog(onDismissRequest = { showSpeed = false }, title = { Text("Playback speed") },
        text = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (speed in listOf(0.75f, 1f, 1.25f, 1.5f, 2f)) {
                    FilterChip(preferences.speed == speed, {
                        model.setSpeed(speed)
                        showSpeed = false
                    }, { Text(speedLabel(speed)) })
                }
            }
        },
        confirmButton = { TextButton({ showSpeed = false }) { Text("Close") } },
    )
}

@Composable
private fun LyricsChip(active: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = FilterChipDefaults.shape
    Surface(
        modifier = Modifier.minimumInteractiveComponentSize().clip(shape)
            .combinedClickable(
                role = Role.Checkbox,
                onLongClickLabel = "Lyrics options",
                onLongClick = onLongClick,
                onClick = onClick,
            )
            .semantics { selected = active },
        shape = shape,
        color = if (active) colors.secondaryContainer else Color.Transparent,
        contentColor = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant,
        border = FilterChipDefaults.filterChipBorder(enabled = true, selected = active),
    ) {
        Row(Modifier.heightIn(min = FilterChipDefaults.Height).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.Lyrics, null, Modifier.size(18.dp))
            Text("Lyrics", style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun NowPlayingArtwork(model: EggPlayerModel, api: Subsonic, track: Track, playback: Playback, lyrics: Boolean,
    showLyricsOptions: Boolean, onOpenLyrics: () -> Unit, dismissLyricsOptions: () -> Unit) {
    val ink = LocalInk.current
    AnimatedContent(
        targetState = lyrics,
        modifier = Modifier.fillMaxWidth().aspectRatio(1f),
        transitionSpec = {
            val swap = if (ink) EnterTransition.None togetherWith ExitTransition.None
                else fadeIn(tween(220)) togetherWith fadeOut(tween(180))
            swap.using(null)
        },
        label = "Cover and lyrics",
    ) { showLyrics ->
        if (showLyrics) {
            LyricsPanel(model, api, track, playback, showLyricsOptions && lyrics, dismissLyricsOptions)
        } else {
            val shape = RoundedCornerShape(22.dp)
            val modifier = Modifier.fillMaxSize()
            val coverModifier = if (track.isEpisode || lyrics) modifier else modifier.clip(shape)
                .clickable(role = Role.Button, onClickLabel = "Show lyrics", onClick = onOpenLyrics)
                .semantics { contentDescription = "Cover art" }
            Cover(track.cover, coverModifier, 900, shape)
        }
    }
}

private fun speedLabel(speed: Float) = "${speed.toString().removeSuffix(".0")}×"

private fun signedPitch(semitones: Int) = if (semitones > 0) "+$semitones" else semitones.toString()

@Composable
private fun PitchDialog(current: Int, apply: (Int) -> Unit, close: () -> Unit) {
    var pitch by remember(current) { mutableIntStateOf(current) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Playback pitch") },
        text = {
            Column {
                val label = if (pitch == 0) "Original pitch"
                    else "${signedPitch(pitch)} ${if (abs(pitch) == 1) "semitone" else "semitones"}"
                Text(label, style = MaterialTheme.typography.titleMedium)
                Slider(
                    value = pitch.toFloat(),
                    onValueChange = { pitch = it.roundToInt() },
                    onValueChangeFinished = { apply(pitch) },
                    valueRange = -12f..12f,
                    steps = 23,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("−12", style = MaterialTheme.typography.labelMedium)
                    Text("0", style = MaterialTheme.typography.labelMedium)
                    Text("+12", style = MaterialTheme.typography.labelMedium)
                }
            }
        },
        dismissButton = {
            TextButton({
                pitch = 0
                apply(0)
            }, enabled = pitch != 0) { Text("Reset") }
        },
        confirmButton = {
            TextButton({
                apply(pitch)
                close()
            }) { Text("Done") }
        },
    )
}

@Composable
private fun SleepTimerDialog(model: EggPlayerModel, timer: SleepTimer, close: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text("Sleep timer") },
        text = {
            Column {
                when (timer) {
                    SleepTimer.Off -> Unit
                    SleepTimer.EndOfTrack -> Text("Playback will pause at the end of the track.")
                    is SleepTimer.Deadline -> {
                        val remaining = ((timer.elapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0) + 59_999) / 60_000
                        Text("$remaining min remaining")
                    }
                }
                for ((minutes, label) in listOf(15 to "15 minutes", 30 to "30 minutes", 45 to "45 minutes",
                    60 to "60 minutes", 0 to "End of track")) {
                    TextButton({
                        model.setSleepTimer(minutes)
                        close()
                    }, Modifier.fillMaxWidth()) { Text(label) }
                }
                if (timer != SleepTimer.Off) TextButton({
                    model.cancelSleepTimer()
                    close()
                }, Modifier.fillMaxWidth()) { Text("Turn off timer") }
            }
        },
        confirmButton = { TextButton(close) { Text("Close") } },
    )
}

@Composable
private fun Timeline(model: EggPlayerModel, playback: Playback) {
    val intervalMs = if (LocalInk.current) 1_000L else 450L
    val position by livePosition(model, playback, intervalMs)
    var preview by remember(playback.current?.id) { mutableStateOf<Float?>(null) }
    val duration = playback.duration
    val end = duration.coerceAtLeast(1).toFloat()
    val value = (preview ?: position.toFloat()).coerceIn(0f, end)
    Column {
        Slider(value, { preview = it }, Modifier.semantics { contentDescription = "Playback position" },
            valueRange = 0f..end, enabled = duration > 0, onValueChangeFinished = {
                preview?.let { model.seek(it.toLong()) }
                preview = null
            })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatTime(value.toLong()), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (playback.buffering) Text("Buffering…", style = MaterialTheme.typography.labelMedium)
            Text(formatTime(duration), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun livePosition(model: EggPlayerModel, playback: Playback, intervalMs: Long, tick: Boolean = true): State<Long> {
    return produceState(playback.position,
        playback.current?.id, playback.index, playback.playing, playback.position, tick, intervalMs) {
        value = model.position()
        while (playback.playing && tick) {
            delay(intervalMs)
            value = model.position()
        }
    }
}

@Composable
fun QueueScreen(model: EggPlayerModel, playback: Playback, back: () -> Unit) {
    var clear by remember { mutableStateOf(false) }
    var save by remember { mutableStateOf(false) }
    var keepCurrent by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }
    FullScreen {
        ScreenHeader("Queue", back) {
            if (playback.queue.isNotEmpty()) Box {
                IconButton({ options = true }) { Icon(Icons.Rounded.MoreVert, "Queue options") }
                DropdownMenu(options, { options = false }) {
                    DropdownMenuItem({ Text("Save queue as playlist") }, {
                        options = false
                        save = true
                    }, enabled = playback.queue.all(Track::onNavidrome))
                    DropdownMenuItem({ Text("Keep only current track") }, {
                        options = false
                        keepCurrent = true
                    }, enabled = playback.queue.size > 1)
                    DropdownMenuItem({ Text("Clear queue") }, {
                        options = false
                        clear = true
                    })
                }
            }
        }
        if (playback.queue.isEmpty()) StateMessage("Queue is empty")
        else QueueTracks(model, playback)
    }
    if (clear) AlertDialog(onDismissRequest = { clear = false }, title = { Text("Clear the playback queue?") },
        dismissButton = { TextButton({ clear = false }) { Text("Cancel") } },
        confirmButton = { TextButton({ clear = false; model.clearQueue() }) { Text("Clear queue") } })
    if (save) NameDialog("Save queue as playlist", "", { save = false }) { name ->
        save = false
        model.saveQueue(name)
    }
    if (keepCurrent) AlertDialog(onDismissRequest = { keepCurrent = false }, title = { Text("Keep only the current track?") },
        dismissButton = { TextButton({ keepCurrent = false }) { Text("Cancel") } },
        confirmButton = {
            TextButton({
                keepCurrent = false
                model.keepCurrentTrack()
            }) { Text("Keep current track") }
        },
    )
}

internal fun formatTime(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
