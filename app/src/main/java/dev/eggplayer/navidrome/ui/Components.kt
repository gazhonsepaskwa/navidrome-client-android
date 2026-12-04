package dev.eggplayer.navidrome.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import dev.eggplayer.navidrome.R
import dev.eggplayer.navidrome.data.Album
import dev.eggplayer.navidrome.data.BrowseKey
import dev.eggplayer.navidrome.data.Subsonic
import dev.eggplayer.navidrome.data.Server
import dev.eggplayer.navidrome.data.Track
import dev.eggplayer.navidrome.data.userMessage
import dev.eggplayer.navidrome.appGraph
import kotlinx.coroutines.CancellationException

val LocalServer = staticCompositionLocalOf<Server?> { null }
internal val LocalPlaybackAvailability = staticCompositionLocalOf { PlaybackAvailability(true, emptySet()) }
internal val LocalCatalogRevision = staticCompositionLocalOf { 0 }
val ScreenSide = 22.dp

internal data class PlaybackAvailability(val online: Boolean, private val downloaded: Set<String>) {
    val hasDownloads get() = downloaded.isNotEmpty()
    fun canPlay(track: Track) = track.hasAudio && (online || track.id in downloaded)
    fun canPlayAny(tracks: List<Track>) = tracks.any(::canPlay)
}

@Composable
fun SortMenu(options: List<Pair<String, String>>, current: String, select: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val selected = options.firstOrNull { it.first == current }?.second
    Box {
        IconButton({ open = true }) { Icon(Icons.AutoMirrored.Rounded.Sort, selected?.let { "Sort by $it" } ?: "Sort") }
        DropdownMenu(open, { open = false }) {
            for ((value, label) in options) DropdownMenuItem(
                text = { Text(label, color = if (value == current) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface) },
                onClick = {
                    open = false
                    select(value)
                },
            )
        }
    }
}

@Composable
fun EggPlayerMark(modifier: Modifier = Modifier) {
    Icon(
        painter = painterResource(R.drawable.ic_egg_player_egg),
        contentDescription = null,
        modifier = modifier,
        tint = MaterialTheme.colorScheme.primary,
    )
}

@Composable
internal fun PlayPauseIcon(playing: Boolean, size: Dp = 24.dp) {
    val description = if (playing) "Pause" else "Play"
    if (LocalInk.current) {
        Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, description, Modifier.size(size))
        return
    }
    Crossfade(
        targetState = playing,
        modifier = Modifier.size(size).semantics { contentDescription = description },
        animationSpec = tween(durationMillis = 140),
        label = "Play and pause",
    ) { showPause ->
        Icon(if (showPause) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.fillMaxSize())
    }
}

@Composable
fun Cover(
    id: String?,
    modifier: Modifier,
    pixels: Int = 320,
    shape: Shape = RoundedCornerShape(12.dp),
    fallback: ImageVector = Icons.Rounded.MusicNote,
) {
    val context = LocalContext.current
    val server = LocalServer.current
    val ink = LocalInk.current
    val scheme = MaterialTheme.colorScheme
    val border = if (ink) Modifier.border(1.dp, scheme.outline, shape) else Modifier
    val grayscale = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) }
    val online = LocalPlaybackAvailability.current.online
    val model = remember(server, id, pixels, online) {
        server?.let { context.appGraph.artwork(it, id, pixels) }?.let {
            ImageRequest.Builder(context).data(it).crossfade(false)
                .networkCachePolicy(if (online) CachePolicy.ENABLED else CachePolicy.DISABLED)
                .build()
        }
    }
    Box(modifier.clip(shape).background(scheme.surfaceContainerHigh).then(border), contentAlignment = Alignment.Center) {
        if (!ink) {
            Canvas(Modifier.fillMaxSize()) {
                val center = Offset(size.width * .72f, size.height * .8f)
                val radius = size.minDimension * .67f
                repeat(7) { index ->
                    drawCircle(scheme.primary.copy(alpha = .14f), radius * (index + 1) / 7, center, style = Stroke(1.dp.toPx()))
                }
            }
        }
        Icon(fallback, null, Modifier.fillMaxSize(.35f), tint = scheme.onSurfaceVariant)
        if (model != null) {
            AsyncImage(model, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                colorFilter = if (ink) grayscale else null)
        }
    }
}

@Composable
fun ScreenHeader(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = if (onBack == null) ScreenSide else 6.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        Text(title, Modifier.weight(1f).padding(vertical = 12.dp), style = MaterialTheme.typography.headlineMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, action: (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(horizontal = ScreenSide),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        if (action != null) {
            IconButton(action) {
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, "See all $title", tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
fun TextRows(title: String, subtitle: String, modifier: Modifier = Modifier, active: Boolean = false,
    dimmed: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val titleColor = when {
        dimmed -> colors.onSurface.copy(alpha = 0.70f)
        active -> colors.primary
        else -> colors.onSurface
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, color = titleColor, style = MaterialTheme.typography.titleMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, textDecoration = if (active && LocalInk.current)
                androidx.compose.ui.text.style.TextDecoration.Underline else null)
        if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun TrackRow(
    track: Track, onPlay: () -> Unit, onMore: (() -> Unit)?,
    modifier: Modifier = Modifier, active: Boolean = false, subtitle: String = track.artist,
    index: Int? = null, onPlayNext: (() -> Unit)? = null, dimmed: Boolean = false,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val available = LocalPlaybackAvailability.current.canPlay(track)
    val row: @Composable (Modifier) -> Unit = { rowModifier ->
        Row(
            rowModifier.fillMaxWidth().alpha(if (available) 1f else 0.45f)
                .clickable(enabled = available, role = Role.Button, onClickLabel = "Play ${track.title}", onClick = onPlay)
                .padding(start = ScreenSide, end = 8.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (index != null) {
                Text(index.toString(), Modifier.size(28.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium)
            } else {
                val artwork = Modifier.size(46.dp)
                Cover(track.cover, if (dimmed) artwork.alpha(0.50f) else artwork, 160, RoundedCornerShape(8.dp))
            }
            TextRows(track.title, subtitle, Modifier.weight(1f), active, dimmed)
            trailing()
            if (onMore != null && available) IconButton(onMore) { Icon(Icons.Rounded.MoreVert, "Options for ${track.title}") }
        }
    }
    if (onPlayNext != null && available && !track.isEpisode) SwipeToPlayNext(modifier, onPlayNext, row)
    else row(modifier)
    if (LocalInk.current) HorizontalDivider(Modifier.padding(horizontal = ScreenSide))
}

@Composable
fun CatalogRow(title: String, subtitle: String, cover: String?, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = ScreenSide, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Cover(cover, Modifier.size(53.dp), 160, RoundedCornerShape(9.dp), icon)
        TextRows(title, subtitle, Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (LocalInk.current) HorizontalDivider(Modifier.padding(horizontal = ScreenSide))
}

@Composable
fun AlbumTile(album: Album, modifier: Modifier = Modifier, open: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = open),
        verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Cover(album.cover, Modifier.fillMaxWidth().aspectRatio(1f))
        TextRows(album.title, album.artist, Modifier.padding(horizontal = 2.dp))
    }
}

@Composable
fun AlbumRail(albums: List<Album>, open: (Album) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = ScreenSide),
        horizontalArrangement = Arrangement.spacedBy(13.dp)) {
        items(albums.distinctBy(Album::id), key = Album::id) { album ->
            AlbumTile(album, Modifier.size(width = 137.dp, height = 191.dp)) { open(album) }
        }
    }
}

@Composable
fun StateMessage(title: String, detail: String? = null, retry: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(30.dp), verticalArrangement = Arrangement.spacedBy(9.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.titleMedium,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (detail != null) Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (retry != null) TextButton(retry) { Text("Try again") }
    }
}

@Composable
fun Loading() {
    if (LocalInk.current) StateMessage("Loading…")
    else Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
    }
}

sealed interface Remote<out T> {
    data object Loading : Remote<Nothing>
    data class Ready<T>(val value: T) : Remote<T>
    data class Failed(val message: String) : Remote<Nothing>
}

@Composable
internal fun <T : Any> loadRemote(
    api: Subsonic, key: BrowseKey<T>, vararg refreshKeys: Any?,
    onLoadComplete: ((Boolean) -> Unit)? = null, load: suspend (T?) -> T,
): Pair<Remote<T>, () -> Unit> {
    val entry = remember(api.server, key) { api.server.browseCache.entry(key) }
    val value by entry.value.collectAsStateWithLifecycle()
    var retry by remember(entry) { mutableIntStateOf(0) }
    var error by remember(entry) { mutableStateOf<String?>(null) }
    val online = LocalPlaybackAvailability.current.online
    val catalogRevision = if (online) 0 else LocalCatalogRevision.current
    LaunchedEffect(entry, api, online, catalogRevision, *refreshKeys, retry) {
        error = null
        val succeeded = try {
            entry.update(load)
            true
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            // Keep showing the last result when a background refresh fails.
            if (entry.value.value == null) error = failure.userMessage()
            false
        }
        onLoadComplete?.invoke(succeeded)
    }
    val result = value?.let { Remote.Ready(it) } ?: error?.let { Remote.Failed(it) } ?: Remote.Loading
    return result to { retry++ }
}

@Composable
internal fun <T : Any> RemoteContent(
    api: Subsonic, key: BrowseKey<T>, vararg refreshKeys: Any?, load: suspend (T?) -> T, content: @Composable (T) -> Unit,
) {
    val (result, retry) = loadRemote(api, key, *refreshKeys, load = load)
    when (result) {
        Remote.Loading -> Loading()
        is Remote.Ready -> content(result.value)
        is Remote.Failed -> StateMessage("Couldn’t load this page", result.message, retry)
    }
}
