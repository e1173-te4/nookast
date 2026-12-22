package ru.e1173.nookast.designsystem

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned

/**
 * Lifts Play and its light over the screen dimmed for the source card (DEC-082). While the dim shows,
 * Play's own drawing is recorded in its place and drawn above the dim instead, once: there is no opening
 * in the dim and no edge to see, the glow is as strong as ever, and the light keeps breathing.
 */
@Stable
class PlaySpotlight internal constructor(internal val layer: GraphicsLayer) {
    /** Play is recorded only while something draws it above a dim. */
    internal var lit by mutableStateOf(false)

    // The same coordinates object reports every move, so each report must count as a change.
    internal var play by mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy())
    internal var dim by mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy())

    /**
     * Play's corner inside the dim, or null when it must stay where it is: no dim, or Play scrolled partly
     * out of view. Measured between the two, so the player opening or being dragged down (it scales) moves both.
     */
    internal fun placeAboveDim(): Offset? {
        if (!lit) return null
        val play = play?.takeIf { it.isAttached } ?: return null
        val dim = dim?.takeIf { it.isAttached } ?: return null
        val root = play.findRootCoordinates()
        val whole = root.localBoundingBoxOf(play, clipBounds = false)
        val visible = root.localBoundingBoxOf(play, clipBounds = true)
        if (visible.width < whole.width - 1f || visible.height < whole.height - 1f) return null
        return dim.localPositionOf(play, Offset.Zero)
    }
}

/** The spotlight of the screen that can dim itself; null elsewhere, and Play draws as always. */
val LocalPlaySpotlight = compositionLocalOf<PlaySpotlight?> { null }

@Composable
fun rememberPlaySpotlight(): PlaySpotlight {
    val layer = rememberGraphicsLayer()
    return remember(layer) { PlaySpotlight(layer) }
}

/** On Play itself, outermost: its place and, while lit, its drawing with the glow around it. */
internal fun Modifier.playSpotlightSource(spotlight: PlaySpotlight?): Modifier = if (spotlight == null) this else {
    this
        .onGloballyPositioned { spotlight.play = it }
        .drawWithContent {
            if (spotlight.placeAboveDim() != null) {
                // Not drawn here: a second glow under the dim would add to the one above it.
                spotlight.layer.record { this@drawWithContent.drawContent() }
            } else {
                drawContent()
            }
        }
}

/** Play above the dim. Takes no touch: a tap here still belongs to the dim below. */
@Composable
internal fun PlayAboveDim(spotlight: PlaySpotlight) {
    DisposableEffect(spotlight) {
        // [NookFocusScrim] sets and clears [PlaySpotlight.lit]; this is for the whole screen leaving.
        onDispose {
            spotlight.lit = false
            spotlight.dim = null
        }
    }
    Spacer(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { spotlight.dim = it }
            .drawBehind {
                val place = spotlight.placeAboveDim() ?: return@drawBehind
                translate(place.x, place.y) { drawLayer(spotlight.layer) }
            },
    )
}
