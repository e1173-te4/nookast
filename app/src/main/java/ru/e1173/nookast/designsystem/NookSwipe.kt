package ru.e1173.nookast.designsystem

import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a swipe does, said by its colour. */
enum class NookSwipeTone { ACCENT, NEUTRAL, DESTRUCTIVE }

/** One side of a [NookSwipeRow]. */
class NookSwipeAction(
    val label: String,
    val tone: NookSwipeTone,
    val glyph: @Composable (Modifier, Color) -> Unit,
    /**
     * true = letting go past the threshold acts at once, for what «Undo» can take back. false = the swipe
     * only opens a button, for what it cannot (DEC-093).
     */
    val immediate: Boolean,
    /** The row goes away with the action, so it flies out instead of springing back. */
    val leaves: Boolean = false,
    val onAction: () -> Unit,
)

/**
 * A row that slides aside over its two actions (BL-070): [start] on a swipe to the right, [end] to the
 * left. The action's own panel grows in the gap the row leaves, so a translucent card shows nothing
 * through. Every action needs a place in the row's menu too: TalkBack and tiles have no swipe.
 */
@Composable
fun NookSwipeRow(
    itemKey: Any,
    start: NookSwipeAction?,
    end: NookSwipeAction?,
    shape: Shape,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    var offset by remember(itemKey) { mutableFloatStateOf(0f) }
    var width by remember { mutableFloatStateOf(0f) }
    val moved by remember(itemKey) { derivedStateOf { offset != 0f } }
    val scope = rememberCoroutineScope()
    val haptics = rememberNookHaptics()
    val reduced = rememberReducedMotion()
    val onStart by rememberUpdatedState(start)
    val onEnd by rememberUpdatedState(end)
    val density = LocalDensity.current
    val revealPx = with(density) { REVEAL.toPx() }
    val job = remember(itemKey) { arrayOfNulls<Job>(1) }
    // The hand let go past the threshold: until the row has settled nothing else can be asked of it.
    var taken by remember(itemKey) { mutableStateOf(false) }

    suspend fun settle(target: Float) {
        if (reduced) offset = target else animate(offset, target, animationSpec = NookMotion.standard()) { value, _ -> offset = value }
    }

    fun move(block: suspend () -> Unit) {
        job[0]?.cancel()
        job[0] = scope.launch { block() }
    }

    fun act(action: NookSwipeAction, target: Float) {
        if (taken) return
        taken = true
        move {
            try {
                if (action.leaves) {
                    // The row may scroll out of the list meanwhile: what the hand did still counts.
                    try {
                        settle(target)
                    } finally {
                        action.onAction()
                    }
                    // Still here: nothing was written.
                    delay(STAYED_MS)
                } else {
                    action.onAction()
                }
                settle(0f)
            } finally {
                taken = false
            }
        }
    }

    Box(modifier.fillMaxWidth().onSizeChanged { width = it.width.toFloat() }) {
        if (moved) {
            val action = if (offset > 0f) start else end
            if (action != null) {
                SwipePanel(action, shape, { abs(offset) }, Modifier.align(if (offset > 0f) Alignment.CenterStart else Alignment.CenterEnd)) {
                    act(action, if (offset > 0f) width else -width)
                }
            }
        }
        Box(
            Modifier
                .offset { IntOffset(offset.roundToInt(), 0) }
                .pointerInput(itemKey) {
                    fun threshold(action: NookSwipeAction?) =
                        if (action?.immediate == true) maxOf(revealPx, width * COMMIT_FRACTION) else revealPx * REVEAL_FRACTION

                    fun action() = if (offset > 0f) onStart else onEnd
                    detectHorizontalDragGestures(
                        onDragStart = { if (!taken) job[0]?.cancel() },
                        onDragEnd = {
                            if (taken) return@detectHorizontalDragGestures
                            val action = action()
                            val side = if (offset > 0f) 1f else -1f
                            when {
                                action == null || abs(offset) < threshold(action) -> move { settle(0f) }
                                action.immediate -> act(action, side * width)
                                else -> move { settle(side * revealPx) }
                            }
                        },
                        onDragCancel = { if (!taken) move { settle(0f) } },
                        onHorizontalDrag = { change, amount ->
                            change.consume()
                            if (taken) return@detectHorizontalDragGestures
                            val previous = abs(offset)
                            val furthest: (NookSwipeAction?) -> Float = { if (it == null) 0f else if (it.immediate) width else revealPx }
                            offset = (offset + amount).coerceIn(-furthest(onEnd), furthest(onStart))
                            val limit = threshold(action())
                            // Crossing the point where letting go acts (design audit 4.4).
                            if ((previous >= limit) != (abs(offset) >= limit)) haptics.threshold()
                        },
                    )
                },
        ) {
            content()
            // An open button: a tap on the row closes it and starts nothing.
            if (moved) {
                Box(
                    Modifier
                        .matchParentSize()
                        .clickable(remember { MutableInteractionSource() }, indication = null) { if (!taken) move { settle(0f) } }
                        .clearAndSetSemantics {},
                )
            }
        }
    }
}

/** The action's panel in the gap beside the row, as wide as the gap and as tall as the row. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.SwipePanel(
    action: NookSwipeAction,
    shape: Shape,
    gapPx: () -> Float,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val colors = LocalNookastColors.current
    val (background, content) = when (action.tone) {
        NookSwipeTone.ACCENT -> scheme.primaryContainer to scheme.onPrimaryContainer
        NookSwipeTone.NEUTRAL -> colors.surface to colors.textPrimary
        NookSwipeTone.DESTRUCTIVE -> scheme.errorContainer to scheme.onErrorContainer
    }
    Box(Modifier.matchParentSize()) {
        Box(
            modifier
                .fillMaxHeight()
                .layout { measurable, constraints ->
                    val panel = (gapPx() - PANEL_GAP.toPx()).roundToInt().coerceAtLeast(0)
                    val placeable = measurable.measure(Constraints.fixed(panel, constraints.maxHeight))
                    layout(panel, constraints.maxHeight) { placeable.place(0, 0) }
                }
                .clip(shape)
                .background(background)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.requiredWidth(REVEAL).padding(horizontal = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                action.glyph(Modifier.size(20.dp), content)
                Text(
                    action.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = content,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private val REVEAL = 96.dp
private val PANEL_GAP = 6.dp
private const val REVEAL_FRACTION = 0.42f
private const val COMMIT_FRACTION = 0.33f
private const val STAYED_MS = 700L
