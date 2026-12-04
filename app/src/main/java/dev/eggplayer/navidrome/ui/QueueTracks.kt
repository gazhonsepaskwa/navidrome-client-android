package dev.eggplayer.navidrome.ui

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.eggplayer.navidrome.data.Track
import kotlin.math.abs
import kotlin.math.roundToInt

private val HandleSize = 48.dp

@Composable
internal fun QueueTracks(model: EggPlayerModel, playback: Playback) {
    val queue by rememberUpdatedState(playback.queue)
    val list = rememberLazyListState()
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current
    val ink = LocalInk.current
    var drag by remember { mutableStateOf<QueueDrag?>(null) }
    val activeDrag = drag?.takeIf { it.queue == playback.queue }
    val originalOrder = remember(playback.queue.size) { playback.queue.indices.toList() }
    val ordered = activeDrag?.order ?: originalOrder

    LaunchedEffect(Unit) {
        if (playback.index in playback.queue.indices) list.scrollToItem(playback.index)
    }
    LaunchedEffect(activeDrag) {
        val moving = activeDrag ?: return@LaunchedEffect
        val edge = with(density) { 72.dp.toPx() }
        val scrollSpeed = with(density) { 850.dp.toPx() }
        var previousFrame = withFrameNanos { it }
        while (true) {
            val frame = withFrameNanos { it }
            val layout = list.layoutInfo
            val height = layout.viewportSize.height
            val threshold = edge.coerceAtMost(height / 3f)
            if (threshold > 0f) {
                val speed = when {
                    moving.fingerY < threshold -> (moving.fingerY - threshold) / threshold
                    moving.fingerY > height - threshold -> (moving.fingerY - height + threshold) / threshold
                    else -> 0f
                }.coerceIn(-1f, 1f)
                val seconds = ((frame - previousFrame) / 1_000_000_000f).coerceAtMost(.04f)
                if (speed != 0f && list.scrollBy(speed * scrollSpeed * seconds) != 0f) {
                    moving.updateTarget(list)
                }
            }
            previousFrame = frame
        }
    }

    Box(Modifier.fillMaxSize().clipToBounds()) {
        LazyColumn(
            Modifier.fillMaxSize().pointerInput(list, layoutDirection, model) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val tracks = queue
                    val distanceFromEnd = if (layoutDirection == LayoutDirection.Ltr) size.width - down.position.x
                        else down.position.x
                    if (down.isConsumed || tracks.size < 2 || distanceFromEnd !in 0f..HandleSize.toPx()) {
                        return@awaitEachGesture
                    }
                    val item = list.layoutInfo.visibleItemsInfo.firstOrNull {
                        down.position.y >= it.offset && down.position.y < it.offset + it.size
                    } ?: return@awaitEachGesture
                    val source = item.key as Int
                    if (source !in tracks.indices) return@awaitEachGesture

                    // Reserve the handle gesture before the row's click and the list's scroll handlers see it.
                    down.consume()
                    var moving: QueueDrag? = null
                    var dropped = false
                    try {
                        while (true) {
                            val change = awaitPointerEvent(PointerEventPass.Initial).changes
                                .firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed || tracks != queue) break
                            change.consume()
                            if (!change.pressed) {
                                dropped = true
                                break
                            }
                            if (moving == null && abs(change.position.y - down.position.y) > viewConfiguration.touchSlop) {
                                moving = QueueDrag(tracks, source, item.size, down.position.y - item.offset, change.position.y)
                                drag = moving
                            }
                            moving?.let {
                                it.fingerY = change.position.y
                                it.updateTarget(list)
                            }
                        }
                    } finally {
                        val finished = moving
                        if (finished != null && drag === finished) {
                            list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
                            drag = null
                            if (dropped) model.moveQueue(finished.source, finished.order.indexOf(finished.source), tracks)
                        }
                    }
                }
            },
            state = list,
            contentPadding = PaddingValues(bottom = 14.dp),
        ) {
            items(ordered, key = { it }) { index ->
                val lifted = activeDrag?.source == index
                val modifier = when {
                    lifted -> Modifier.alpha(0f).clearAndSetSemantics { }
                    activeDrag != null && !ink -> Modifier.animateItem(
                        fadeInSpec = null, placementSpec = tween(150), fadeOutSpec = null,
                    )
                    else -> Modifier
                }
                QueueTrack(playback.queue[index], playback.index == index, modifier,
                    play = { model.select(index) }, remove = { model.removeQueue(index) },
                    moves = if (playback.queue.size < 2) null else buildList {
                        if (index > 0) add(CustomAccessibilityAction("Move up") {
                            model.moveQueue(index, index - 1, playback.queue)
                        })
                        if (index < playback.queue.lastIndex) add(CustomAccessibilityAction("Move down") {
                            model.moveQueue(index, index + 1, playback.queue)
                        })
                    })
            }
        }
        if (activeDrag != null) {
            val moving = activeDrag.source
            QueueTrack(playback.queue[moving], playback.index == moving,
                Modifier.offset { IntOffset(0, activeDrag.top.roundToInt()) }
                    .clearAndSetSemantics { }
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                play = {}, remove = {}, moves = emptyList())
        }
    }
}

@Composable
private fun QueueTrack(track: Track, active: Boolean, modifier: Modifier,
    play: () -> Unit, remove: () -> Unit, moves: List<CustomAccessibilityAction>?) {
    Box(modifier) {
        TrackRow(track, play, null,
            modifier = Modifier.padding(end = if (moves == null) 0.dp else HandleSize), active = active,
            trailing = {
                IconButton(remove) { Icon(Icons.Rounded.Delete, "Remove from queue") }
            })
        if (moves != null) Box(
            Modifier.align(Alignment.CenterEnd).size(HandleSize).semantics {
                contentDescription = "Reorder ${track.title}"
                customActions = moves
            },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.DragHandle, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private class QueueDrag(
    val queue: List<Track>,
    val source: Int,
    private val height: Int,
    private val grabOffset: Float,
    startY: Float,
) {
    var fingerY by mutableFloatStateOf(startY)
    val top get() = fingerY - grabOffset
    var order by mutableStateOf(queue.indices.toList())
        private set

    fun updateTarget(list: LazyListState) {
        val layout = list.layoutInfo
        val center = top + height / 2f
        val hovered = layout.visibleItemsInfo.firstOrNull { center < it.offset + it.size }
            ?: layout.visibleItemsInfo.lastOrNull() ?: return
        val from = order.indexOf(source)
        val to = order.indexOf(hovered.key as Int)
        if (to == from || to == -1) return
        val midpoint = hovered.offset + hovered.size / 2f
        if ((to > from && center >= midpoint) || (to < from && center <= midpoint)) {
            // Keep the viewport in place if the move replaces the first visible item.
            list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
            order = order.toMutableList().apply {
                add(to, removeAt(from))
            }.toList()
        }
    }
}
