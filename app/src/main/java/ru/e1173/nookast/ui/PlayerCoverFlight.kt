package ru.e1173.nookast.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.player.SetAsideEpisode
import kotlin.math.PI
import kotlin.math.sin

/**
 * The cover on its way (DEC-098): between the big one of the player and the small one of «About», following the
 * finger, and into the shelf button when the episode is set aside. Both ends are where they lie at rest, in the
 * root's coordinates.
 */
@Stable
internal class PlayerCoverFlight(private val page: () -> Float) {
    var big by mutableStateOf<Rect?>(null)
        private set
    var small by mutableStateOf<Rect?>(null)
        private set
    var shelf by mutableStateOf<Rect?>(null)

    /** The pages turn between two known covers: the flying one stands in for both. */
    val turning: Boolean by derivedStateOf { page() in 0.002f..0.998f && big != null && small != null }
    val fraction: Float get() = page()

    // A page moves while it turns; its cover's own place is where it lies once the page has arrived.
    fun placeBig(at: LayoutCoordinates, pageWidth: Float) {
        big = Rect(at.positionInRoot() + Offset(page() * pageWidth, 0f), at.size.toSize())
    }

    fun placeSmall(at: LayoutCoordinates, pageWidth: Float) {
        small = Rect(at.positionInRoot() + Offset((page() - 1f) * pageWidth, 0f), at.size.toSize())
    }

    fun forgetSmall() {
        small = null
    }
}

/** Marks one end of the flight; the cover there is not drawn while its double flies. */
internal fun Modifier.flightEnd(flight: PlayerCoverFlight?, place: PlayerCoverFlight.(LayoutCoordinates) -> Unit): Modifier =
    if (flight == null) this else onGloballyPositioned { flight.place(it) }.graphicsLayer { alpha = if (flight.turning) 0f else 1f }

/** Draws whatever flies, over the pages and under the header. [origin] is this layer's place in the root. */
@Composable
internal fun PlayerCoverFlightLayer(
    flight: PlayerCoverFlight,
    origin: () -> Offset,
    aside: SetAsideEpisode?,
    currentEpisodeId: Int?,
    reduced: Boolean,
    modifier: Modifier = Modifier,
    cover: @Composable (Modifier) -> Unit,
) {
    val colors = LocalNookastColors.current
    Box(modifier.fillMaxSize().clearAndSetSemantics {}) {
        if (flight.turning) {
            Box(
                Modifier.fillMaxSize().drawBehind {
                    // At night a patch of Play's light goes after the cover, up to the lens of the switch.
                    if (!colors.isDark) return@drawBehind
                    val p = flight.fraction
                    val big = flight.big ?: return@drawBehind
                    val from = Offset(size.width / 2f, big.bottom - origin().y + big.height * 0.7f)
                    val to = Offset(size.width * 0.55f, big.top - origin().y - 24.dp.toPx())
                    val at = lerp(from, to, p)
                    val radius = lerp(96.dp.toPx(), 40.dp.toPx(), p)
                    val light = colors.accent.copy(alpha = 0.42f * sin(PI.toFloat() * p))
                    drawCircle(Brush.radialGradient(listOf(light, Color.Transparent), at, radius), radius, at)
                },
            )
            FlyingCover({ flight.big }, { flight.small }, { flight.fraction }, origin, ARC, cover = cover)
        }
        SetAsideFlight(flight, origin, aside, reduced)
    }
}

@Composable
private fun SetAsideFlight(flight: PlayerCoverFlight, origin: () -> Offset, aside: SetAsideEpisode?, reduced: Boolean) {
    // 0 at the big cover, 1 inside the button.
    val way = remember { Animatable(1f) }
    var shown by remember { mutableStateOf<SetAsideEpisode?>(null) }
    var seen by remember { mutableStateOf(aside) }
    LaunchedEffect(aside) {
        val before = seen
        seen = aside
        val spec = tween<Float>(FLIGHT_MS, easing = FastOutSlowInEasing)
        if (reduced || flight.big == null) return@LaunchedEffect
        if (aside != null && aside.entry.episodeId != before?.entry?.episodeId) {
            shown = aside
            way.snapTo(0f)
            way.animateTo(1f, spec)
        } else if (aside == null && before != null && android.os.SystemClock.elapsedRealtime() < before.untilMs) {
            // Gone before its time ran out, so it was returned: the same way back.
            shown = before
            way.snapTo(1f)
            way.animateTo(0f, spec)
        }
        shown = null
    }
    val entry = shown?.entry ?: return
    FlyingCover({ flight.big }, { flight.shelf }, { way.value }, origin, 0f, fade = true) { at ->
        Artwork(
            url = entry.artworkUrl.orEmpty(),
            title = entry.episodeTitle.orEmpty(),
            fallbackUrl = podcastArtworkFallback(entry.podcastName),
            downloaded = false,
            badgeSize = 0.dp,
            cornerRadius = 0.dp,
            decodeSize = SHARED_COVER_DECODE,
            modifier = at,
        )
    }
}

/** One picture laid out at the big end and scaled down the way, so nothing is measured or decoded in flight. */
@Composable
private fun FlyingCover(
    from: () -> Rect?,
    to: () -> Rect?,
    fraction: () -> Float,
    origin: () -> Offset,
    arc: Float,
    fade: Boolean = false,
    cover: @Composable (Modifier) -> Unit,
) {
    val start = from() ?: return
    val side = with(LocalDensity.current) { Size(start.width, start.height).toDpSize() }
    cover(
        Modifier.size(side).graphicsLayer {
            val a = from() ?: return@graphicsLayer
            val b = to() ?: return@graphicsLayer
            val p = fraction()
            val now = lerp(a, b, p)
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = now.width / a.width
            scaleY = now.height / a.height
            translationX = now.left - origin().x + arc * a.width * sin(PI.toFloat() * p)
            translationY = now.top - origin().y - arc * a.height * 0.4f * sin(PI.toFloat() * p)
            // The corners keep their size on screen, whatever the scale.
            shape = RoundedCornerShape(lerp(BIG_CORNER, SMALL_CORNER, p) * density / scaleX.coerceAtLeast(0.05f))
            clip = true
            if (fade) alpha = 1f - ((p - 0.75f) / 0.25f).coerceIn(0f, 1f)
        },
    )
}

private const val ARC = 0.14f
private const val FLIGHT_MS = 460
private const val BIG_CORNER = 12f
private const val SMALL_CORNER = 8f
