package dev.eggplayer.navidrome.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
internal fun SwipeToPlayNext(modifier: Modifier, onPlayNext: () -> Unit, content: @Composable (Modifier) -> Unit) {
    val ink = LocalInk.current
    val colors = MaterialTheme.colorScheme
    val playNext by rememberUpdatedState(onPlayNext)
    var offset by remember(ink) { mutableFloatStateOf(0f) }
    Box(modifier.fillMaxWidth().clipToBounds().pointerInput(ink) {
        val threshold = 72.dp.toPx()
        val limit = 88.dp.toPx()
        coroutineScope {
            var settle: Job? = null
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var distance = 0f
                val start = awaitTouchSlopOrCancellation(down.id) { change, overSlop ->
                    if (overSlop.x > abs(overSlop.y)) {
                        change.consume()
                        distance = overSlop.x
                    }
                } ?: return@awaitEachGesture
                settle?.cancel()
                if (!ink) offset = distance.coerceIn(0f, limit)
                val released = horizontalDrag(start.id) { change ->
                    distance += change.positionChange().x
                    change.consume()
                    if (!ink) offset = distance.coerceIn(0f, limit)
                }
                if (!ink) settle = launch {
                    animate(offset, 0f, animationSpec = tween(140)) { value, _ -> offset = value }
                }
                if (released && distance >= threshold) playNext()
            }
        }
    }) {
        if (!ink) Box(
            Modifier.matchParentSize().drawWithContent {
                if (offset > 0f) clipRect(right = offset) { this@drawWithContent.drawContent() }
            }.background(colors.primaryContainer),
            contentAlignment = AbsoluteAlignment.CenterLeft,
        ) {
            Icon(Icons.Rounded.SkipNext, null, Modifier.absolutePadding(left = ScreenSide),
                tint = colors.onPrimaryContainer)
        }
        val movement = if (ink) Modifier else Modifier.graphicsLayer { translationX = offset }
        content(movement.semantics {
            customActions = listOf(CustomAccessibilityAction("Play next") {
                playNext()
                true
            })
        })
    }
}
