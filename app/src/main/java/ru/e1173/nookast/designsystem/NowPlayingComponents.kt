package ru.e1173.nookast.designsystem

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/*
 * Now Playing components of the approved mockup np-playing-remote-healthy-b (D3). Sizes are the
 * mockup's CSS px = dp at the 346 dp reference width; [scale] enlarges a component for the car
 * profile without changing its proportions. Colours come from the theme tokens only.
 */

private val nook: NookastColors @Composable get() = LocalNookastColors.current

/** Tactile press (DEC-024, §2.2): scale 0.91 on a spring, stiffness 380, damping 0.82. */
@Composable
private fun pressScale(interaction: MutableInteractionSource, @Suppress("UNUSED_PARAMETER") legacy: Float = 0.91f): Float {
    val isPressed by interaction.collectIsPressedAsState()
    val value by animateFloatAsState(
        if (isPressed) PRESSED_SCALE else 1f,
        androidx.compose.animation.core.spring(dampingRatio = 0.82f, stiffness = 380f),
        label = "press",
    )
    return value
}

private const val PRESSED_SCALE = 0.91f

/** Seek button: 64 dp disc with the shared seek icon of the interval ([seekIconRes]). */
@Composable
fun NookSeekButton(
    seconds: Int,
    forward: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
    /** Inside the transport: true when Play stands to the right, false to the left (4.9). */
    playOnRight: Boolean? = null,
    // False while Now Playing previews another episode: the seek would go to what plays (DP-4.2).
    enabled: Boolean = true,
) {
    val colors = nook
    val interaction = remember { MutableInteractionSource() }
    val pressed = pressScale(interaction, 0.9f)
    // DEC-024: 64 dp disc, arc glyph scaled with it (51 dp), number 14 sp.
    val size = 64.dp * scale
    Box(
        modifier
            .size(size)
            .scale(pressed)
            .drawBehind {
                // Night reference (Stitch export, 26.10.2026): dark glass, no accent glow —
                // box-shadow 0 4px 16px rgba(0,0,0,.4) and a 1 px light edge on top.
                if (colors.isDark) drawCssShadow(Color.Black.copy(alpha = 0.40f), 16.dp, this.size.minDimension / 2f, dy = 4.dp)
            }
            .shadow(if (colors.isDark) 0.dp else 6.dp * scale, CircleShape, ambientColor = colors.accent.copy(alpha = 0.10f), spotColor = colors.accent.copy(alpha = 0.10f))
            .background(colors.seekSurface, CircleShape)
            .drawBehind { if (colors.isDark) drawGlassHighlight() }
            .then(if (playOnRight != null) Modifier.seekPlayReflection(playOnRight) else Modifier)
            .border(1.dp, if (colors.isDark) colors.divider.scaleAlpha(0.9f) else colors.surfaceOutline, CircleShape)
            .clickable(interaction, indication = null, role = Role.Button, enabled = enabled, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        // The same drawable as the notification and the mini-player (user: identical everywhere).
        Icon(
            androidx.compose.ui.res.painterResource(seekIconRes(forward, seconds)),
            contentDescription = null,
            tint = if (enabled) colors.textPrimary else colors.textPrimary.copy(alpha = DISABLED_SEEK_ALPHA),
            modifier = Modifier.size(51.dp * scale),
        )
    }
}

/**
 * Play/Pause: 90 dp disc with the accent gradient (135°) and its coloured shadow; in dark themes
 * a sharper glow under it instead (DEC-021).
 */
@Composable
fun NookPlayPauseButton(
    playing: Boolean,
    buffering: Boolean,
    enabled: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
) {
    val colors = nook
    val interaction = remember { MutableInteractionSource() }
    val pressed = pressScale(interaction, 0.95f)
    // DEC-024: 80 dp (the mockups had 90).
    val size = 80.dp * scale
    val glowIntensity by animateFloatAsState(if (playing) 1f else 0.55f, tween(240), label = "playGlow")
    // In the open player the shared light drives the glow (design audit 4.5); elsewhere its own state.
    val playLight = LocalPlayLight.current
    Box(
        modifier
            .size(size)
            .playSpotlightSource(LocalPlaySpotlight.current)
            .scale(pressed)
            .drawBehind {
                if (colors.isDark) {
                    // Night reference: box-shadow 0 0 32px accent .65, 0 0 64px accentStrong .40,
                    // 0 8px 24px black .5 — a tight bright aura, not a wide wash. Dimmer when paused.
                    val r = this.size.minDimension / 2f
                    val k = playLight?.playGlow() ?: glowIntensity
                    drawCssShadow(Color.Black.copy(alpha = 0.5f), 24.dp, r, dy = 8.dp)
                    drawCssShadow(colors.accentStrong.copy(alpha = lit(0.40f * k)), 64.dp, r)
                    drawCssShadow(colors.accent.copy(alpha = lit(0.65f * k)), 32.dp, r)
                }
            }
            .shadow(
                if (colors.isDark) 0.dp else 14.dp * scale,
                CircleShape,
                ambientColor = colors.accent.copy(alpha = 0.45f),
                spotColor = colors.accent.copy(alpha = 0.45f),
            )
            .background(
                if (colors.isDark) SolidColor(colors.accent) else Brush.linearGradient(listOf(colors.accent, colors.accentStrong)),
                CircleShape,
            )
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        // Buffering (design audit 5.3): the glyph stays at 0.6 and a 270° arc turns along the disc's
        // inner edge; the glow keeps the current state.
        Box(Modifier.alpha(if (buffering) BUFFERING_GLYPH_ALPHA else 1f)) { PlayPauseGlyph(playing, colors.onAccent, size) }
        if (buffering) BufferingArc(colors.onAccent, size, scale)
    }
}

/**
 * The Now Playing Play/Pause made small for lists (user, 27.10.2026): the same accent disc and
 * glyphs, the gradient by day and the tight aura at night, scaled to [size].
 */
@Composable
fun NookMiniPlayButton(
    playing: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
) {
    val colors = nook
    val interaction = remember { MutableInteractionSource() }
    val pressed = pressScale(interaction)
    val k = size / 80.dp
    Box(
        modifier
            .size(maxOf(size, 44.dp))
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(size)
                .scale(pressed)
                .drawBehind {
                    if (colors.isDark) {
                        val r = this.size.minDimension / 2f
                        drawCssShadow(colors.accent.copy(alpha = if (playing) 0.55f else 0.35f), 32.dp * k * 1.4f, r)
                    }
                }
                .shadow(if (colors.isDark) 0.dp else 6.dp, CircleShape, ambientColor = colors.accent.copy(alpha = 0.35f), spotColor = colors.accent.copy(alpha = 0.35f))
                .background(
                    if (colors.isDark) SolidColor(colors.accent) else Brush.linearGradient(listOf(colors.accent, colors.accentStrong)),
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            PlayPauseGlyph(playing, colors.onAccent, size)
        }
    }
}

/**
 * The one Play/Pause glyph of the app (user, 27.10.2026): every play disc — Now Playing, the
 * mini-player, episode rows and tiles — draws exactly this, scaled to its [disc] diameter.
 */
@Composable
fun PlayPauseGlyph(playing: Boolean, color: Color, disc: Dp) {
    val k = disc / 80.dp
    // One glyph that morphs (design audit 5.3): the triangle splits into two halves that become the
    // bars over Standard; at rest it draws exactly the Play and Pause of the mockup.
    val reduced = rememberReducedMotion()
    val morph by animateFloatAsState(
        if (playing) 1f else 0f,
        if (reduced) androidx.compose.animation.core.snap() else NookMotion.standard(),
        label = "playPauseMorph",
    )
    androidx.compose.foundation.Canvas(Modifier.size(width = 44.dp * k, height = 40.dp * k)) {
        val unit = this.size.height / 40f
        fun play(x: Float, y: Float) = Offset(unit * (4f + x * 40f / 36f), unit * (y * 40f / 36f))
        fun pause(x: Float, y: Float) = Offset(unit * (4f + x), unit * (2f + y))
        fun at(p: Offset, q: Offset) = androidx.compose.ui.geometry.lerp(p, q, morph)
        val left = listOf(
            at(play(10f, 6f), pause(9.2f, 6.7f)),
            at(play(19.5f, 11.94f), pause(13.3f, 6.7f)),
            at(play(19.5f, 24.06f), pause(13.3f, 29.3f)),
            at(play(10f, 30f), pause(9.2f, 29.3f)),
        )
        val right = listOf(
            at(play(19.5f, 11.94f), pause(22.7f, 6.7f)),
            at(play(29f, 18f), pause(26.8f, 6.7f)),
            at(play(29f, 18f), pause(26.8f, 29.3f)),
            at(play(19.5f, 24.06f), pause(22.7f, 29.3f)),
        )
        // The bars keep soft corners: a round-joined 2.4-unit outline of the same colour around bars
        // inset by its half, so they end at the mockup's 6.5 × 25 units.
        val soften = androidx.compose.ui.graphics.drawscope.Stroke(
            width = unit * MORPH_CORNER * morph,
            join = androidx.compose.ui.graphics.StrokeJoin.Round,
        )
        // Both halves in one path, filled once: their shared edge leaves no seam in the triangle.
        val path = androidx.compose.ui.graphics.Path()
        listOf(left, right).forEach { quad ->
            path.moveTo(quad[0].x, quad[0].y)
            quad.drop(1).forEach { path.lineTo(it.x, it.y) }
            path.close()
        }
        if (morph >= 1f) {
            // At rest the bars are exactly the mockup's Pause: 6.5 × 25 units with radius 3.2.
            listOf(8f, 21.5f).forEach { x ->
                drawRoundRect(
                    color,
                    topLeft = pause(x, 5.5f),
                    size = androidx.compose.ui.geometry.Size(unit * 6.5f, unit * 25f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(unit * 3.2f),
                )
            }
        } else {
            drawPath(path, color)
            if (morph > 0f) drawPath(path, color, style = soften)
        }
    }
}

private const val MORPH_CORNER = 2.4f

private const val BUFFERING_GLYPH_ALPHA = 0.6f
private const val THUMB_RING_TURN_MS = 2400
private const val DISABLED_SEEK_ALPHA = 0.38f

/** A 270° arc 3 dp wide, 4 dp inside the disc, turning once a second (5.3). */
@Composable
private fun BufferingArc(color: Color, disc: Dp, scale: Float) {
    // Still with «remove animations» and outside RESUMED.
    val reduced = !rememberEndlessMotion(decorative = false)
    // Read while drawing (review of audit 5): the arc turns without recomposing the button.
    val clock = rememberLoopClock(!reduced, BUFFERING_TURN_MS)
    androidx.compose.foundation.Canvas(Modifier.size(disc)) {
        val stroke = 3.dp.toPx() * scale
        val inset = 4.dp.toPx() * scale + stroke / 2f
        drawArc(
            color,
            startAngle = clock.value * 360f / BUFFERING_TURN_MS - 90f,
            sweepAngle = 270f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = androidx.compose.ui.geometry.Size(this.size.width - 2f * inset, this.size.height - 2f * inset),
            style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round),
        )
    }
}

private const val BUFFERING_TURN_MS = 1000
private const val MINI_ARC_SCALE = 0.5f

/** Transport row: seek back, Play, seek forward with 24 dp gaps. */
@Composable
fun NookTransport(
    playing: Boolean,
    buffering: Boolean,
    enabled: Boolean,
    seekBackSeconds: Int,
    seekForwardSeconds: Int,
    labels: TransportLabels,
    onSeekBack: () -> Unit,
    onPlayPause: () -> Unit,
    onSeekForward: () -> Unit,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
    // Seek buttons apart from Play: a preview of another episode starts it with Play, while seeking means nothing yet.
    seekEnabled: Boolean = true,
) {
    Row(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(24.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val playLight = LocalPlayLight.current
        NookSeekButton(seekBackSeconds, forward = false, labels.seekBack, onSeekBack, scale = scale, playOnRight = true, enabled = seekEnabled)
        // Each tap sends a wave of light through the reflections (design audit 4.10).
        NookPlayPauseButton(playing, buffering, enabled, if (playing) labels.pause else labels.play, { playLight?.flash(starting = !playing); onPlayPause() }, scale = scale)
        NookSeekButton(seekForwardSeconds, forward = true, labels.seekForward, onSeekForward, scale = scale, playOnRight = false, enabled = seekEnabled)
    }
}

data class TransportLabels(val seekBack: String, val seekForward: String, val play: String, val pause: String)

/**
 * Timeline (thumb spec, Stitch 26.10.2026): 4 dp track split by 4 dp chapter gaps, segments laid
 * out at their real time positions so the fill ends exactly at the thumb's centre and never
 * inside a gap. Tap seeks at once; a drag moves the thumb with the finger and seeks once on
 * release. At night the fill glows (0 0 6px accent .5) and the track has a faint outline.
 */
@Composable
fun NookTimeline(
    positionMs: Long,
    durationMs: Long,
    chapterStartsMs: List<Long>,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
    // False shows the position but takes no touch: a preview of an episode that is not playing.
    enabled: Boolean = true,
    // While it plays the theme's track and thumb move (DEC-061); at rest they are a still picture.
    playing: Boolean = false,
) {
    val colors = nook
    val palette = LocalThemePalette.current
    // Autumn has no motion: its clock never ticks.
    val motion = rememberThemeMotion(playing && enabled && palette != ThemePalette.AUTUMN)
    var dragFraction by remember { mutableFloatStateOf(-1f) }
    val fraction = when {
        dragFraction >= 0f -> dragFraction
        durationMs > 0 -> (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
        else -> 0f
    }
    val segments = remember(chapterStartsMs, durationMs) { timelineSegments(chapterStartsMs, durationMs) }
    val boundaries = remember(segments) { segments.drop(1).map { it.first } }
    // Scrubbing (user, 27.10.2026): the thumb sticks to chapter boundaries, each boundary crossed
    // ticks the vibration motor, and a time bubble above the finger shows where it is going.
    val view = androidx.compose.ui.platform.LocalView.current
    var dragSegment by remember { mutableIntStateOf(-1) }
    fun dragTo(x: Float, width: Int) {
        val snapFraction = TIMELINE_SNAP_DP * view.resources.displayMetrics.density * scale / width
        val next = snapToChapterBoundary((x / width).coerceIn(0f, 1f), boundaries, snapFraction)
        val segment = boundaries.count { it <= next }
        if (dragSegment >= 0 && segment != dragSegment) {
            view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        }
        dragSegment = segment
        dragFraction = next
    }
    // TalkBack reads the position and moves it in steps (U-04, plan 5.5).
    val timelineLabel = androidx.compose.ui.res.stringResource(ru.e1173.nookast.R.string.timeline_position)
    val timelineValue = "${formatScrubTime(positionMs)} / ${formatScrubTime(durationMs)}"
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(24.dp * scale)
            .previewDimmed(!enabled)
            .semantics {
                contentDescription = timelineLabel
                stateDescription = timelineValue
                progressBarRangeInfo = androidx.compose.ui.semantics.ProgressBarRangeInfo(fraction, 0f..1f, steps = 0)
                if (enabled && durationMs > 0) {
                    setProgress { target ->
                        onSeek((target.coerceIn(0f, 1f) * durationMs).toLong())
                        true
                    }
                }
            }
            .pointerInput(durationMs, enabled) {
                if (!enabled || durationMs <= 0) return@pointerInput
                detectTapGestures { offset ->
                    onSeek((offset.x / size.width).coerceIn(0f, 1f).times(durationMs).toLong())
                }
            }
            .pointerInput(durationMs, boundaries, enabled) {
                if (!enabled || durationMs <= 0) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = {
                        dragSegment = -1
                        dragTo(it.x, size.width)
                    },
                    onDragEnd = {
                        onSeek((dragFraction * durationMs).toLong())
                        dragFraction = -1f
                    },
                    onDragCancel = { dragFraction = -1f },
                ) { change, _ -> dragTo(change.position.x, size.width) }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        if (dragFraction >= 0f && durationMs > 0) {
            ScrubTimeBubble(
                text = formatScrubTime((dragFraction * durationMs).toLong()),
                anchorX = maxWidth * dragFraction,
                scale = scale,
            )
        }
        // The theme's track over the whole row, centred in it (DEC-061; Autumn as before).
        Spacer(Modifier.fillMaxSize().graphicsLayer().themedTimeline(palette, colors, segments, fraction, motion, scale))
        val box = thumbBox(palette) * scale
        val density = LocalDensity.current
        // The Beacon house stands on its wave; every other thumb sits on the straight track.
        val rise = if (palette == ThemePalette.BEACON) {
            with(density) { beaconWaveDy((maxWidth * fraction).toPx(), 1.dp.toPx() * scale).toDp() }
        } else {
            0.dp
        }
        NookTimelineThumb(
            palette = palette,
            scale = scale,
            active = dragFraction >= 0f,
            motion = motion,
            modifier = Modifier.offset(x = maxWidth * fraction - box / 2, y = rise),
        )
    }
}

/**
 * Dims a control of an episode that is only previewed, not played (DP-2.2). [Modifier.alpha]
 * renders into an offscreen buffer the size of the control: the timeline's 24 dp row then cut the
 * Winter disc at the top and bottom and half the thumb at 0 % and 100 %, and the chapter pill
 * lost the Play light above it. Here the alpha goes onto each drawing instead, with no clip.
 */
fun Modifier.previewDimmed(dimmed: Boolean): Modifier =
    if (!dimmed) {
        this
    } else {
        graphicsLayer {
            alpha = PREVIEW_DIM_ALPHA
            compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
        }
    }

private const val PREVIEW_DIM_ALPHA = 0.45f

/**
 * A chapter boundary within [threshold] of [fraction] pulls the thumb onto itself. The very start
 * pulls too, and wins over a boundary as near (user, 9.11.2026: a short intro chapter made 00:00
 * unreachable, the thumb kept landing on its end).
 */
internal fun snapToChapterBoundary(fraction: Float, boundaries: List<Float>, threshold: Float): Float {
    if (fraction <= threshold) return 0f
    val nearest = boundaries.minByOrNull { kotlin.math.abs(it - fraction) } ?: return fraction
    return if (kotlin.math.abs(nearest - fraction) <= threshold) nearest else fraction
}

internal fun formatScrubTime(positionMs: Long): String {
    val total = (positionMs / 1_000).coerceAtLeast(0)
    val hours = total / 3_600
    val minutes = total % 3_600 / 60
    val seconds = total % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(java.util.Locale.ROOT, hours, minutes, seconds)
    } else {
        "%d:%02d".format(java.util.Locale.ROOT, minutes, seconds)
    }
}

private const val TIMELINE_SNAP_DP = 10f

/** The scrub position above the finger, which itself covers the thumb (user, 27.10.2026). */
@Composable
private fun ScrubTimeBubble(text: String, anchorX: Dp, scale: Float) {
    val colors = nook
    val density = LocalDensity.current
    val lift = with(density) { (44.dp * scale).roundToPx() }
    val x = with(density) { anchorX.roundToPx() }
    androidx.compose.ui.window.Popup(
        popupPositionProvider = object : androidx.compose.ui.window.PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: androidx.compose.ui.unit.IntRect,
                windowSize: androidx.compose.ui.unit.IntSize,
                layoutDirection: androidx.compose.ui.unit.LayoutDirection,
                popupContentSize: androidx.compose.ui.unit.IntSize,
            ): androidx.compose.ui.unit.IntOffset = androidx.compose.ui.unit.IntOffset(
                (anchorBounds.left + x - popupContentSize.width / 2)
                    .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
                (anchorBounds.top - lift).coerceAtLeast(0),
            )
        },
    ) {
        InterfaceScaled { Text(
            text,
            style = TextStyle(
                fontFamily = Manrope,
                fontSize = 15.sp * scale,
                fontWeight = FontWeight(700),
                fontFeatureSettings = "tnum",
                color = colors.textPrimary,
            ),
            modifier = Modifier
                .background(colors.surface.copy(alpha = 1f), RoundedCornerShape(10.dp * scale))
                .border(1.dp, colors.trackFill.copy(alpha = 0.6f), RoundedCornerShape(10.dp * scale))
                .padding(horizontal = 10.dp * scale, vertical = 4.dp * scale),
        ) }
    }
}

/** Segment bounds as fractions of the duration; one segment without chapters. */
internal fun timelineSegments(chapterStartsMs: List<Long>, durationMs: Long): List<Pair<Float, Float>> {
    if (durationMs <= 0) return listOf(0f to 1f)
    val starts = (listOf(0L) + chapterStartsMs.filter { it in 1 until durationMs }).distinct().sorted()
    // A chapter shorter than 1 % of the episode would be a dot: merge it into the previous one.
    val kept = starts.filterIndexed { index, start -> index == 0 || start - starts[index - 1] >= durationMs / 100 }
    return kept.mapIndexed { index, start ->
        start.toFloat() / durationMs to ((kept.getOrNull(index + 1) ?: durationMs).toFloat() / durationMs)
    }
}

/** Elapsed and remaining time under the timeline: 12/600, tabular figures. */
@Composable
fun NookTimecodes(
    elapsed: String,
    remaining: String,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
    center: (@Composable () -> Unit)? = null,
    /** The source pill (DEC-069): given the room between the times, so it never runs into them. */
    centerFitted: (@Composable (maxWidth: androidx.compose.ui.unit.Dp) -> Unit)? = null,
) {
    if (centerFitted != null) {
        val measurer = androidx.compose.ui.text.rememberTextMeasurer()
        val fittedStyle = TextStyle(fontFamily = Manrope, fontSize = 12.sp * scale, fontWeight = FontWeight(600), lineHeight = 18.sp * scale, fontFeatureSettings = "tnum", color = nook.textSecondary)
        androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 2.dp)) {
            val density = androidx.compose.ui.platform.LocalDensity.current
            val times = with(density) {
                maxOf(
                    measurer.measure(elapsed, fittedStyle, maxLines = 1).size.width,
                    measurer.measure(remaining, fittedStyle, maxLines = 1).size.width,
                ).toDp()
            }
            val room = (maxWidth - 8.dp - (times + 8.dp) * 2).coerceAtLeast(0.dp)
            Text(elapsed, style = fittedStyle, modifier = Modifier.align(Alignment.TopStart))
            Text(remaining, style = fittedStyle, modifier = Modifier.align(Alignment.TopEnd))
            Box(Modifier.align(Alignment.TopCenter).padding(top = 8.dp * scale)) { centerFitted(room) }
        }
        return
    }
    val style = TextStyle(
        fontFamily = Manrope,
        fontSize = 12.sp * scale,
        fontWeight = FontWeight(600),
        lineHeight = 18.sp * scale,
        fontFeatureSettings = "tnum",
        color = nook.textSecondary,
    )
    // [center]: the source chip between the times, like Lossless in Apple Music (DEC-029). It is
    // centred on the screen, not between texts of different widths, and sits a little lower.
    Box(modifier.fillMaxWidth().padding(horizontal = 2.dp)) {
        Text(elapsed, style = style, modifier = Modifier.align(Alignment.TopStart))
        Text(remaining, style = style, modifier = Modifier.align(Alignment.TopEnd))
        if (center != null) {
            Box(Modifier.align(Alignment.TopCenter).padding(top = 8.dp * scale)) { center() }
        }
    }
}

/**
 * Chapter pill: surface card, radius 12, prev/next chevrons in accent, title 12.5/500 that slides
 * ±16 dp in the paging direction. [placeholder] ("no chapters") is muted; no dot before the title
 * (user, APK-3.3). In dark themes Play lights it from above, as in the night effects reference
 * (Stitch export, 26.10.2026): a narrow radial beam from 12 dp above the card, an accent top edge,
 * light spilling upwards and a dark drop shadow; full while playing, half when paused.
 */
@Composable
fun NookChapterPill(
    title: String,
    previousLabel: String,
    nextLabel: String,
    onPrevious: (() -> Unit)?,
    onNext: (() -> Unit)?,
    modifier: Modifier = Modifier,
    placeholder: Boolean = false,
    playing: Boolean = false,
    chapterIndex: Int = 0,
    scale: Float = 1f,
) {
    val colors = nook
    val shiftPx = with(androidx.compose.ui.platform.LocalDensity.current) { 16.dp.roundToPx() }
    val shape = RoundedCornerShape(12.dp * scale)
    val intensity by animateFloatAsState(
        // Spec says 25 % when paused; at 25 % the ray was invisible on the phone (APK-3.4 review).
        if (playing) 1f else 0.5f,
        tween(300, easing = androidx.compose.animation.core.FastOutSlowInEasing),
        label = "focalRay",
    )
    // The open player's light reaches the pill 60 ms after Play (design audit 4.5, 4.10, 4.11).
    val playLight = LocalPlayLight.current
    // Read while drawing: the light moves without recomposing the pill (review of audit 5).
    val k = { playLight?.reflection(PlayLightDelay.CHAPTER) ?: intensity }
    Row(
        modifier
            .fillMaxWidth()
            .drawBehind {
                // Night reference: box-shadow 0 -2px 14px accent .22 (Play's light spilling up),
                // 0 4px 12px black .3.
                if (colors.isDark) {
                    val r = 12.dp.toPx() * scale
                    drawCssShadow(Color.Black.copy(alpha = 0.30f), 12.dp, r, dy = 4.dp)
                    drawCssShadow(colors.accent.copy(alpha = lit(0.22f * k())), 14.dp, r, dy = (-2).dp)
                }
            }
            .clip(shape)
            .background(colors.surface)
            .drawWithCache {
                // radial-gradient(circle at 50% -12px, accent .32 0%, accent .08 45%, surface 85%):
                // a CSS circle without a size reaches the farthest corner, so the beam is about
                // as wide as half the card — narrower than the earlier 68 % of the width.
                val focus = Offset(size.width / 2f, -12.dp.toPx())
                val reach = kotlin.math.hypot(size.width / 2f, size.height + 12.dp.toPx())
                val cone = Brush.radialGradient(
                    0f to colors.accent.copy(alpha = lit(0.32f * k())),
                    0.45f to colors.accent.copy(alpha = lit(0.08f * k())),
                    0.85f to Color.Transparent,
                    center = focus,
                    radius = reach,
                )
                // border-top: 1px accent .7, the other sides the hairline outline.
                val edge = Brush.verticalGradient(
                    0f to colors.accent.copy(alpha = lit(0.70f * k())),
                    0.35f to colors.divider,
                    1f to colors.divider,
                )
                onDrawBehind {
                    if (colors.isDark) {
                        drawRect(cone)
                        drawRoundRect(
                            edge,
                            topLeft = Offset(0.5.dp.toPx(), 0.5.dp.toPx()),
                            size = androidx.compose.ui.geometry.Size(size.width - 1.dp.toPx(), size.height - 1.dp.toPx()),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx() * scale),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()),
                        )
                    }
                }
            }
            .then(if (colors.isDark) Modifier else Modifier.border(1.dp, colors.surfaceOutline, shape))
            .padding(horizontal = 12.dp * scale, vertical = 8.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChevronButton(NookIcons.ChevronLeft, previousLabel, onPrevious, scale)
        Row(
            Modifier.weight(1f).padding(horizontal = 8.dp * scale),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AnimatedContent(
                targetState = chapterIndex to title,
                transitionSpec = {
                    val forward = targetState.first >= initialState.first
                    val shift = if (forward) 16 else -16
                    val motion = androidx.compose.animation.core.spring<androidx.compose.ui.unit.IntOffset>(dampingRatio = 0.82f, stiffness = 380f)
                    (androidx.compose.animation.slideInHorizontally(motion) { if (shift > 0) shiftPx else -shiftPx } + fadeIn(tween(180))) togetherWith
                        (androidx.compose.animation.slideOutHorizontally(motion) { if (shift > 0) -shiftPx else shiftPx } + fadeOut(tween(120)))
                },
                label = "chapter",
            ) { (_, text) ->
                Text(
                    text,
                    style = TextStyle(fontFamily = Manrope, fontSize = 12.5.sp * scale, fontWeight = FontWeight(500), lineHeight = 16.sp * scale),
                    color = if (placeholder) colors.textSecondary else colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        ChevronButton(NookIcons.ChevronRight, nextLabel, onNext, scale)
    }
}

@Composable
private fun ChevronButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: (() -> Unit)?, scale: Float) {
    val colors = nook
    val interaction = remember { MutableInteractionSource() }
    val pressed = pressScale(interaction, 0.75f)
    Box(
        Modifier
            .size(24.dp * scale)
            .scale(pressed)
            .clickable(interaction, indication = null, enabled = onClick != null, role = Role.Button) { onClick?.invoke() }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            null,
            tint = if (onClick != null) colors.accent else colors.accent.copy(alpha = 0.35f),
            modifier = Modifier.size(16.dp * scale),
        )
    }
}

enum class DockDownloadState { IDLE, DOWNLOADING, DOWNLOADED }

/**
 * Action dock: "Download" (idle → progress ring → done) and "Played", split by a 1 dp divider,
 * surface card radius 16, 36 dp buttons.
 */
@Composable
fun NookActionDock(
    downloadState: DockDownloadState,
    downloadProgress: Float?,
    downloadLabel: String,
    downloadEnabled: Boolean,
    playedLabel: String,
    played: Boolean,
    onDownload: () -> Unit,
    onPlayed: () -> Unit,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
    /** The size alone, for a room too narrow for the whole label. */
    downloadShortLabel: String? = null,
    boost: DockBoost? = null,
    /** Where the dock stands in the window. */
    onBoundsInWindow: (androidx.compose.ui.geometry.Rect) -> Unit = {},
) {
    val colors = nook
    // The weaker reflection of Play: it now dims with the pill on pause (design audit 4.5).
    val playLight = LocalPlayLight.current
    val dk = { playLight?.reflection(PlayLightDelay.DOCK) ?: 1f }
    val shape = RoundedCornerShape(16.dp * scale)
    Box(
        modifier
            .fillMaxWidth()
            .onGloballyPositioned { onBoundsInWindow(it.boundsInWindow()) }
            .drawBehind {
                // Night reference: box-shadow 0 -2px 16px accent .12, 0 4px 16px black .35.
                if (colors.isDark) {
                    val r = 16.dp.toPx() * scale
                    drawCssShadow(Color.Black.copy(alpha = 0.35f), 16.dp, r, dy = 4.dp)
                    drawCssShadow(colors.accent.copy(alpha = lit(0.12f * dk())), 16.dp, r, dy = (-2).dp)
                }
            }
            .shadow(if (colors.isDark) 0.dp else 4.dp, shape, spotColor = colors.accent.copy(alpha = 0.10f), ambientColor = colors.accent.copy(alpha = 0.05f))
            .clip(shape)
            .background(colors.surface)
            .drawWithCache {
                // radial-gradient(circle at 50% -16px, accent .20 0%, accent .03 60%, surface 100%)
                // and border-top accent .45: the second, weaker reflection of Play.
                val cone = Brush.radialGradient(
                    0f to colors.accent.copy(alpha = lit(0.20f * dk())),
                    0.60f to colors.accent.copy(alpha = lit(0.03f * dk())),
                    1f to Color.Transparent,
                    center = Offset(size.width / 2f, -16.dp.toPx()),
                    radius = kotlin.math.hypot(size.width / 2f, size.height + 16.dp.toPx()),
                )
                val edge = Brush.verticalGradient(
                    0f to colors.accent.copy(alpha = lit(0.45f * dk())),
                    0.35f to colors.divider,
                    1f to colors.divider,
                )
                onDrawBehind {
                    if (colors.isDark) {
                        drawRect(cone)
                        drawRoundRect(
                            edge,
                            topLeft = Offset(0.5.dp.toPx(), 0.5.dp.toPx()),
                            size = androidx.compose.ui.geometry.Size(size.width - 1.dp.toPx(), size.height - 1.dp.toPx()),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(16.dp.toPx() * scale),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()),
                        )
                    }
                }
            }
            .then(if (colors.isDark) Modifier else Modifier.border(1.dp, colors.surfaceOutline, shape))
            .padding(horizontal = 16.dp * scale, vertical = 10.dp * scale),
    ) {
        // The boost button gets the focus back from the panel it opened.
        val boostFocus = remember { androidx.compose.ui.focus.FocusRequester() }
        var boostWasOpen by remember { androidx.compose.runtime.mutableStateOf(false) }
        val focusGuided = rememberFocusGuided()
        androidx.compose.runtime.LaunchedEffect(boost?.expanded) {
            val closed = boostWasOpen && boost?.expanded == false
            boostWasOpen = boost?.expanded == true
            if (closed && focusGuided()) {
                // The button is laid out a frame after the panel begins to leave.
                androidx.compose.runtime.withFrameNanos { }
                boostFocus.requestFocus()
            }
        }
        // DEC-083: the dock turns into the boost and back in its own place, at its own height.
        AnimatedContent(
            targetState = boost?.expanded == true,
            transitionSpec = { fadeIn(NookMotion.fast()) togetherWith fadeOut(NookMotion.fast()) },
            label = "dock boost",
        ) { boosting ->
            if (boosting && boost != null) {
                DockBoostPanel(boost, scale)
                return@AnimatedContent
            }
            // Three buttons stand by their content with equal air between; two share the dock in halves.
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                DockButton(downloadLabel, downloadEnabled, onDownload, Modifier.weight(1f, fill = boost == null), scale, downloadShortLabel) {
                    Box(Modifier.size(24.dp * scale).background(colors.tintContainer, CircleShape), contentAlignment = Alignment.Center) {
                        when (downloadState) {
                            DockDownloadState.IDLE -> Icon(NookIcons.Download, null, tint = colors.accentText, modifier = Modifier.size(14.dp * scale))
                            DockDownloadState.DOWNLOADING -> if (downloadProgress == null) {
                                CircularProgressIndicator(color = colors.accentText, strokeWidth = 2.dp, modifier = Modifier.size(16.dp * scale))
                            } else {
                                CircularProgressIndicator(
                                    progress = { downloadProgress.coerceIn(0f, 1f) },
                                    color = colors.accentText,
                                    trackColor = colors.accent.copy(alpha = 0.25f),
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp * scale),
                                )
                            }
                            DockDownloadState.DOWNLOADED -> Icon(NookIcons.Check, null, tint = colors.accentText, modifier = Modifier.size(14.dp * scale))
                        }
                    }
                }
                // The boost's own disc parts the two: lines beside it would only crowd its value.
                if (boost != null) DockBoostButton(boost, scale, boostFocus) else Box(Modifier.width(1.dp).height(24.dp * scale).background(colors.divider))
                val dockHaptics = rememberNookHaptics()
                // Marking played is confirmed by touch (design audit 4.4).
                DockButton(playedLabel, !played, { if (!played) dockHaptics.confirm(); onPlayed() }, Modifier.weight(1f, fill = boost == null), scale) {
                    Box(
                        Modifier
                            .size(20.dp * scale)
                            // Night reference: the confirmed check glows (0 0 8px accent .5).
                            .drawBehind { if (colors.isDark && played) drawCssShadow(colors.listened.copy(alpha = 0.5f), 8.dp, this.size.minDimension / 2f) }
                            .shadow(if (colors.isDark) 0.dp else 3.dp, CircleShape, spotColor = colors.listened.copy(alpha = 0.35f))
                            .background(if (played) colors.listened else colors.listened.copy(alpha = 0.18f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            NookIcons.CheckBold,
                            null,
                            tint = if (played) colors.onAccent else colors.listened,
                            modifier = Modifier.size(12.dp * scale),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DockButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
    scale: Float,
    shortLabel: String? = null,
    icon: @Composable () -> Unit,
) {
    val colors = nook
    val labelStyle = TextStyle(fontFamily = Manrope, fontSize = 13.sp * scale, fontWeight = FontWeight(600), lineHeight = 19.5.sp * scale, color = colors.textPrimary)
    val measurer = rememberTextMeasurer()
    // Large type may shrink back to its plain size on the glass: the word stays whole.
    val largeType = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
    Row(
        modifier
            .height(36.dp * scale)
            // The press shows in the button's own rounded shape, not as a box (user, 31.10.2026).
            .clip(RoundedCornerShape(12.dp * scale))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (shortLabel == null) Modifier else Modifier.semantics { contentDescription = label })
            // BL-010: a long «Download · 69 MB» shrinks before it reaches the divider instead of touching it.
            .padding(horizontal = 4.dp * scale),
        horizontalArrangement = Arrangement.spacedBy(8.dp * scale, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        // A label with the file's size (DEC-069) shrinks to 10 sp before it takes an ellipsis.
        BoxWithConstraints(Modifier.weight(1f, fill = false)) {
            val shown = if (shortLabel != null && constraints.hasBoundedWidth &&
                measurer.measure(label, labelStyle.copy(fontSize = 11.5.sp * scale), maxLines = 1, softWrap = false).size.width > constraints.maxWidth
            ) {
                shortLabel
            } else {
                label
            }
            androidx.compose.foundation.text.BasicText(
                shown,
                style = labelStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 10.sp * scale / largeType, maxFontSize = 13.sp * scale, stepSize = .5.sp),
            )
        }
    }
}

enum class SourceHealth { HEALTHY, CHECKING, UNAVAILABLE, LOCAL }

/**
 * Sound quality word for a bitrate (DEC-029): SD below 96 kbps, HD up to 191, HQ from 192; null
 * when the bitrate is unknown.
 */
fun qualityLabel(bitrateKbps: Int?): String? = when {
    bitrateKbps == null || bitrateKbps <= 0 -> null
    bitrateKbps < 96 -> "SD"
    bitrateKbps < 192 -> "HD"
    else -> "HQ"
}

/**
 * Source chip under the timeline (DEC-029, replaces the badge over the artwork): a quiet capsule
 * like Apple Music's Lossless mark — status glyph (a softly glowing dot; a spinning ring while
 * checking or buffering; a check for a verified file on the device; coral when the source is
 * unreachable), the source word and the quality tag in a hairline frame. Tap opens the details.
 */
@Composable
fun NookSourceChip(
    label: String,
    quality: String?,
    health: SourceHealth,
    busy: Boolean,
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
    // Replaces the status glyph, e.g. with the bars of another episode playing.
    glyph: (@Composable () -> Unit)? = null,
) {
    val colors = nook
    val coral = if (colors.isDark) Color(0xFFFF6E61) else Color(0xFFED6575)
    val tone = if (health == SourceHealth.UNAVAILABLE) coral else colors.textSecondary
    val interaction = remember { MutableInteractionSource() }
    val pressed = pressScale(interaction)
    Row(
        modifier
            .scale(pressed)
            .height(28.dp * scale)
            .background(colors.textSecondary.copy(alpha = if (colors.isDark) 0.12f else 0.09f), CircleShape)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription }
            .padding(horizontal = 11.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp * scale),
    ) {
        when {
            glyph != null -> glyph()
            busy || health == SourceHealth.CHECKING -> CircularProgressIndicator(
                color = colors.textSecondary,
                strokeWidth = 1.5.dp * scale,
                modifier = Modifier.size(11.dp * scale),
            )
            health == SourceHealth.LOCAL -> Icon(NookIcons.CheckBold, null, tint = colors.success, modifier = Modifier.size(12.dp * scale))
            else -> {
                val dot = if (health == SourceHealth.UNAVAILABLE) coral else colors.success
                Box(
                    Modifier
                        .size(7.dp * scale)
                        .drawBehind { drawGlowCircle(dot.copy(alpha = 0.7f), center, size.minDimension / 2f, 6.dp) }
                        .background(dot, CircleShape),
                )
            }
        }
        Text(
            label,
            style = TextStyle(fontFamily = Manrope, fontSize = 12.5.sp * scale, lineHeight = 16.sp * scale, fontWeight = FontWeight(600)),
            color = tone,
            maxLines = 1,
        )
        if (quality != null && health != SourceHealth.UNAVAILABLE) {
            Box(
                Modifier
                    .border(1.dp, tone.copy(alpha = 0.55f), RoundedCornerShape(3.dp * scale))
                    .padding(horizontal = 3.dp * scale),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    quality,
                    style = TextStyle(
                        fontFamily = Manrope,
                        fontSize = 9.5.sp * scale,
                        lineHeight = 13.sp * scale,
                        fontWeight = FontWeight(800),
                        letterSpacing = 0.04.em,
                    ),
                    color = tone,
                )
            }
        }
    }
}

/**
 * The way back to what plays while Now Playing previews another episode (DP-4.2, X-2). It stands
 * where the source chip stands, but reads as an action: the label says where it leads, the text
 * and a hairline are in the accent, and a return arrow closes it. [glyph] shows the playing
 * episode's state (bars that move while it plays). Never wider than [maxWidth]: the label is cut
 * with an ellipsis before it reaches the times beside it.
 */
@Composable
fun NookReturnChip(
    label: String,
    onClick: () -> Unit,
    contentDescription: String,
    maxWidth: Dp,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
    glyph: (@Composable () -> Unit)? = null,
) {
    val colors = nook
    val interaction = remember { MutableInteractionSource() }
    val pressed = pressScale(interaction)
    Row(
        modifier
            .widthIn(max = maxWidth)
            .scale(pressed)
            .height(30.dp * scale)
            .background(colors.accent.copy(alpha = if (colors.isDark) 0.16f else 0.10f), CircleShape)
            .border(1.dp, colors.accent.copy(alpha = if (colors.isDark) 0.45f else 0.35f), CircleShape)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription }
            .padding(start = 11.dp * scale, end = 9.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp * scale),
    ) {
        glyph?.invoke()
        Text(
            label,
            style = TextStyle(fontFamily = Manrope, fontSize = 12.5.sp * scale, lineHeight = 16.sp * scale, fontWeight = FontWeight(700)),
            color = colors.accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(NookIcons.ChevronRight, null, tint = colors.accent, modifier = Modifier.size(14.dp * scale))
    }
}

/**
 * Source badge over the artwork: capsule, translucent surface, status dot and 11/700 text. Width
 * follows the text so it never overflows (DEC-022).
 */
@Composable
fun NookSourceBadge(
    label: String,
    health: SourceHealth,
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
) {
    val colors = nook
    val dot = when (health) {
        SourceHealth.HEALTHY -> colors.success
        SourceHealth.LOCAL -> null // a verified file on the device needs no status dot
        SourceHealth.CHECKING -> colors.textSecondary
        SourceHealth.UNAVAILABLE -> Color(0xFFED6575)
    }
    // Night reference: rgba(14,12,22,.65) glass, 1 px white .16 rim, 0 2px 8px black .4.
    val background = if (colors.isDark) Color(0xA60E0C16) else Color(0xC7FFFFFF)
    Row(
        modifier
            .drawBehind { if (colors.isDark) drawCssShadow(Color.Black.copy(alpha = 0.4f), 8.dp, this.size.height / 2f, dy = 2.dp) }
            .background(background, CircleShape)
            .border(if (colors.isDark) 1.dp else 0.75.dp, if (colors.isDark) Color(0x29FFFFFF) else Color(0xE6FFFFFF), CircleShape)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription }
            .padding(horizontal = 8.dp * scale, vertical = 4.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp * scale),
    ) {
        if (dot != null) {
            Box(
                Modifier
                    .size(8.dp * scale)
                    .drawBehind {
                        if (colors.isDark) drawGlowCircle(dot.copy(alpha = 0.8f), center, this.size.minDimension / 2f - 1.dp.toPx(), 6.dp)
                        else drawCircle(dot.copy(alpha = 0.35f))
                    }
                    .padding(1.dp * scale)
                    .background(dot, CircleShape),
            )
        }
        Text(
            label,
            style = TextStyle(fontFamily = Manrope, fontSize = 11.sp * scale, fontWeight = FontWeight(700), lineHeight = 13.sp * scale, letterSpacing = (-0.01).em),
            color = if (colors.isDark) Color(0xFFCBD5E1) else colors.textPrimary,
            maxLines = 1,
        )
    }
}

/** Header tab: 13.5 sp, bold and underlined (2.5 dp accent) when selected, medium otherwise. */
@Composable
fun NookHeaderTab(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, scale: Float = 1f) {
    val colors = nook
    Box(
        modifier
            .clip(RoundedCornerShape(8.dp * scale))
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(bottom = 4.dp * scale),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Text(
            label,
            style = TextStyle(
                fontFamily = Manrope,
                fontSize = 13.5.sp * scale,
                fontWeight = FontWeight(if (selected) 700 else 500),
                lineHeight = 20.25.sp * scale,
                letterSpacing = (-0.025).em,
            ),
            color = if (selected) colors.textPrimary else colors.textSecondary,
            modifier = Modifier.padding(bottom = 4.dp * scale),
        )
        if (selected) {
            Box(Modifier.matchParentWidth().height(2.5.dp * scale).background(colors.accent, CircleShape))
        }
    }
}

private fun Modifier.matchParentWidth(): Modifier = this.then(Modifier.fillMaxWidth())

/** Title block: 20/750 title, 14/550 podcast name, centred. */
@Composable
fun NookNowPlayingTitle(title: String, podcast: String, onPodcastClick: () -> Unit, modifier: Modifier = Modifier, scale: Float = 1f) {
    val colors = nook
    androidx.compose.foundation.layout.Column(modifier.padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            title,
            style = TextStyle(fontFamily = Manrope, fontSize = 20.sp * scale, fontWeight = FontWeight(750), lineHeight = 25.sp * scale, letterSpacing = (-0.02).em),
            color = colors.textPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Text(
            podcast,
            style = TextStyle(fontFamily = Manrope, fontSize = 14.sp * scale, fontWeight = FontWeight(550), lineHeight = 21.sp * scale, letterSpacing = (-0.025).em),
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp * scale).clip(RoundedCornerShape(8.dp * scale)).clickable(onClick = onPodcastClick),
        )
    }
}

/** Box of the theme's thumb; the thumb's centre sits on the end of the timeline fill. */
internal fun thumbBox(palette: ThemePalette): Dp = when (palette) {
    ThemePalette.LAVENDER -> 24.dp // the 17 dp gem and its ambient shadow
    ThemePalette.WINTER, ThemePalette.MINT -> 28.dp // the disc of the mockups
    ThemePalette.AUTUMN -> 36.dp // the fixed exception of the thumb spec: 36 dp box, centred
    ThemePalette.SIGNATURE -> 26.dp // the pearl and its halo
    ThemePalette.ON_AIR -> 16.dp // the needle, its lamp and glow draw past the box
    ThemePalette.FIREFLY -> 28.dp // the ball and its halo
    ThemePalette.BEACON -> 20.dp // the house stands on the box's centre; its beam draws past the box
}

/** The full height a thumb draws, for showing it alone at a given size (the empty state). */
internal fun thumbExtent(palette: ThemePalette): Dp = when (palette) {
    ThemePalette.ON_AIR -> 32.dp
    ThemePalette.BEACON -> 28.dp
    else -> thumbBox(palette)
}

/**
 * Timeline thumb of the Stitch mockups, for good (user, 31.10.2026: the trial option became the
 * thumb): Lavender «Prism Gem» with its rim, the Winter snowflake and the Mint leaf in their discs,
 * the Autumn maple PNG and the Signature pearl, each with its own soft glow; the On Air needle, the
 * Firefly ball and the Beacon lighthouse of DEC-061. While scrubbing ([active]) it grows to 1.15 on a
 * 400/0.80 spring and glows 25 % brighter. [motion] plays the theme's thumb motion (DEC-061; Autumn
 * has none); [compact] fits it into the settings row's box (the Beacon house centred, a short beam).
 */
@Composable
fun NookTimelineThumb(
    palette: ThemePalette,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
    active: Boolean = false,
    motion: ThemeMotion = ThemeMotion.Still,
    compact: Boolean = false,
) {
    val colors = nook
    val dark = colors.isDark
    val grow by animateFloatAsState(
        if (active) 1.15f else 1f,
        androidx.compose.animation.core.spring(dampingRatio = 0.80f, stiffness = 400f),
        label = "thumbGrow",
    )
    val boost = if (active) 1.25f else 1f
    Box(modifier.size(thumbBox(palette) * scale).scale(grow), contentAlignment = Alignment.Center) {
        when (palette) {
            // The still drawing and its motion are separate layers (the motion Spacer has its own graphicsLayer):
            // a frame of motion redraws only that layer, never the still drawing beside it.
            ThemePalette.LAVENDER -> {
                Canvas(Modifier.fillMaxSize()) {
                    drawPrismGem(center, unit = 1.dp.toPx() * scale, glow = (if (dark) 0.45f else 0.32f) * boost, stitchRim = true)
                }
                Spacer(Modifier.fillMaxSize().graphicsLayer().lavenderSparks(scale, motion))
            }
            ThemePalette.ON_AIR -> Spacer(Modifier.fillMaxSize().graphicsLayer().onAirNeedle(scale, colors, motion))
            ThemePalette.FIREFLY -> Spacer(Modifier.fillMaxSize().graphicsLayer().fireflyBall(scale, colors, motion))
            ThemePalette.BEACON -> Spacer(Modifier.fillMaxSize().graphicsLayer().beaconLighthouse(scale, colors, motion, compact))
            // The glyph in a 28 dp disc of frosted glass with the mockups' two outlines.
            ThemePalette.WINTER -> ThumbDisc(
                disc = if (dark) Color(0xF5131B2A) else Color(0xEBFFFFFF),
                ring = if (dark) Color(0x9938BDF8) else Color(0xFF7DD3FC),
                glow = Color(0xFF38BDF8).copy(alpha = (if (dark) 0.5f else 0.3f) * boost),
                dark = dark,
                size = 28.dp * scale,
                active = active,
            ) {
                GlowingThumb(
                    androidx.compose.ui.graphics.vector.rememberVectorPainter(NookThumbs.Snowflake),
                    glow = Color(0xFF0284C7).copy(alpha = 0.35f * boost),
                    sigma = (4f * 0.21f * scale).dp,
                    dy = (2f * 0.21f * scale).dp,
                    // DEC-061: the snowflake turns slowly while it plays.
                    modifier = Modifier.size(21.dp * scale).graphicsLayer { rotationZ = winterTurn(motion) },
                )
            }
            // The mockups' own leaf (user, 31.10.2026: the redrawn one was not as good): the 24-unit
            // leaf path, 16 dp in #34D399 with a 4 px accent glow at night, 20 dp in #059669 by day.
            ThemePalette.MINT -> ThumbDisc(
                disc = if (dark) Color(0xF50C241E) else Color(0xEBFFFFFF),
                ring = if (dark) Color(0xB310B981) else Color(0xFF6EE7B7),
                glow = Color(0xFF10B981).copy(alpha = (if (dark) 0.5f else 0.3f) * boost),
                dark = dark,
                size = 28.dp * scale,
                active = active,
            ) {
                GlowingThumb(
                    androidx.compose.ui.graphics.vector.rememberVectorPainter(if (dark) NookThumbs.StitchLeafNight else NookThumbs.StitchLeafDay),
                    glow = if (dark) Color(0xFF10B981).copy(alpha = 0.8f * boost) else Color(0xFF064E3B).copy(alpha = 0.12f),
                    sigma = (if (dark) 2f else 0.5f).dp * scale,
                    dy = (if (dark) 0f else 1f).dp * scale,
                    // DEC-061: the leaf flutters about its stalk while it plays.
                    modifier = Modifier.size((if (dark) 16.dp else 20.dp) * scale).graphicsLayer {
                        rotationZ = mintFlutter(motion)
                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.2f, 0.9f)
                    },
                )
            }
            // Signature: the icon's two waves of hair, peach and lavender, meeting in one disc
            // (user, 29.10.2026: a marker from the icon and the theme, without an outline).
            ThemePalette.SIGNATURE -> {
                val glow = (if (dark) 0.42f else 0.26f) * boost
                Spacer(Modifier.fillMaxSize().graphicsLayer().signatureHalo(8.5f * scale, glow, motion))
                Canvas(Modifier.fillMaxSize()) {
                    drawSignatureWave(center, r = 8.5.dp.toPx() * scale, glow = glow, halo = false)
                }
            }
            // Warm amber glow in dark themes only, no outline (thumb spec §2.2).
            ThemePalette.AUTUMN -> GlowingThumb(
                androidx.compose.ui.res.painterResource(ru.e1173.nookast.R.drawable.thumb_autumn_maple),
                glow = if (dark) Color(0xFFD97706).copy(alpha = 0.35f * boost) else null,
                sigma = 3.dp * scale,
                dy = 0.dp,
            )
        }
        // DEC-061: tiny snowflakes fall from the Winter thumb while it plays.
        if (palette == ThemePalette.WINTER) {
            Spacer(Modifier.fillMaxSize().graphicsLayer().winterSnow(28f, scale, motion, dark))
        }
    }
}

/**
 * The 28 dp disc of the Stitch Winter and Mint thumbs (mockup markup), redrawn richer (user,
 * 31.10.2026: the ring came out oval — a timeline row lower than 28 dp squeezed it — and the
 * mockup's second outline was missing). Always a circle of [size]:
 * - a soft halo in the accent (0 0 12px accent at night, a lighter one by day);
 * - a frosted disc, lit from the top;
 * - the mockup's two outlines: a 1 dp ring in the accent that runs light → full → light around it
 *   like ice or a leaf's edge, and a hairline inside it (white by day, a pale accent at night);
 * - while scrubbing ([active]) the halo brightens and the ring's light turns slowly.
 */
@Composable
private fun ThumbDisc(
    disc: Color,
    ring: Color,
    glow: Color,
    dark: Boolean,
    size: Dp,
    active: Boolean,
    content: @Composable () -> Unit,
) {
    // The ring stops outside RESUMED.
    val motion = rememberEndlessMotion(decorative = false)
    // Keeps its angle through a pause, like the garland.
    val clock = rememberLoopClock(active && motion, THUMB_RING_TURN_MS)
    val turn = if (active) clock.value * 360f / THUMB_RING_TURN_MS else 0f
    val hairline = if (dark) ring.copy(alpha = 0.35f).compositeOver(Color.White.copy(alpha = 0.25f)) else Color.White.copy(alpha = 0.9f)
    Box(
        Modifier
            .requiredSize(size)
            .drawBehind {
                val r = this.size.minDimension / 2f
                // Halo.
                if (dark) drawCssShadow(glow, 12.dp, r) else drawCssShadow(glow.copy(alpha = glow.alpha * 0.7f), 6.dp, r, dy = 1.dp)
                // Frosted disc, a little lighter at the top as glass under light.
                drawCircle(disc, r)
                drawCircle(
                    Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = if (dark) 0.10f else 0.35f), Color.Transparent),
                        startY = 0f,
                        endY = this.size.height * 0.6f,
                    ),
                    r,
                )
                // Hairline inside the ring.
                val ringWidth = 1.dp.toPx()
                drawCircle(hairline, r - ringWidth * 1.5f, style = androidx.compose.ui.graphics.drawscope.Stroke(0.6.dp.toPx()))
                // The ring: its light runs around it and turns while scrubbing.
                rotate(turn) {
                    drawCircle(
                        Brush.sweepGradient(
                            listOf(ring.copy(alpha = ring.alpha * 0.55f), ring, Color.White.copy(alpha = if (dark) 0.75f else 0.95f).compositeOver(ring), ring, ring.copy(alpha = ring.alpha * 0.55f)),
                        ),
                        r - ringWidth / 2f,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(ringWidth * 1.25f),
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** The thumb picture over a blurred copy of itself in [glow] (API 31+; earlier: no glow). */
@Composable
private fun GlowingThumb(
    painter: androidx.compose.ui.graphics.painter.Painter,
    glow: Color?,
    sigma: Dp,
    dy: Dp,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (glow != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            // The blurred layer is larger than the picture so the glow is not cut at its edges.
            val margin = sigma * 3
            BoxWithConstraints(Modifier.fillMaxSize()) {
                androidx.compose.foundation.Image(
                    painter,
                    contentDescription = null,
                    colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(glow),
                    modifier = Modifier
                        .requiredSize(maxWidth + margin * 2, maxHeight + margin * 2)
                        .graphicsLayer {
                            val radius = ((sigma.toPx() - 0.5f) / 0.57735f).coerceAtLeast(0.5f)
                            renderEffect = androidx.compose.ui.graphics.BlurEffect(radius, radius, androidx.compose.ui.graphics.TileMode.Decal)
                            translationY = dy.toPx()
                        }
                        .padding(margin),
                )
            }
        }
        androidx.compose.foundation.Image(painter, contentDescription = null, modifier = Modifier.fillMaxSize())
    }
}

/** Texts of [NookMiniPlayer] for accessibility. */
data class MiniPlayerLabels(
    val open: String,
    val play: String,
    val pause: String,
    val queue: String,
    val seekBack: String = "",
    val seekForward: String = "",
)

/**
 * Mini-player (Stitch mini-player spec, 26.10.2026): a floating card 56 dp tall with radius 16,
 * 12 dp from the screen sides and 8 dp above the navigation bar (the caller places it). Artwork
 * 40/8 and the titles open Now Playing; Play/Pause is a 38 dp accent disc and the queue a 38 dp
 * quiet button, both with 48 dp touch targets. One continuous 2.5 dp progress line runs along
 * the bottom edge, masked by the corners, with a 6 dp micro thumb on the end of the fill. Light:
 * white with a soft shadow; dark: surface with a faint accent glow. Seek buttons only where
 * [onSeekBack]/[onSeekForward] are given (Fold and car; never on a phone).
 */
@Composable
fun NookMiniPlayer(
    title: String,
    podcastName: String,
    progress: Float,
    playing: Boolean,
    buffering: Boolean,
    enabled: Boolean,
    labels: MiniPlayerLabels,
    onOpen: () -> Unit,
    onPlayPause: () -> Unit,
    onQueue: () -> Unit,
    artwork: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    seekBackSeconds: Int = 10,
    seekForwardSeconds: Int = 30,
    onSeekBack: (() -> Unit)? = null,
    onSeekForward: (() -> Unit)? = null,
    scale: Float = 1f,
    glass: Modifier? = null,
) {
    val colors = nook
    val shape = RoundedCornerShape(16.dp * scale)
    // One edge for every theme (APK-3.6 review: some themes showed an accent outline): a neutral
    // hairline and a soft shadow; over [glass] the card is translucent so the blur shows through.
    val solid = if (colors.isDark) colors.surface.compositeOver(colors.background) else Color.White
    val surface = if (glass != null) solid.copy(alpha = if (colors.isDark) 0.38f else 0.45f) else solid
    val outline = if (colors.isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.07f)
    // Its Play lights the card at night (design audit 4.12).
    val lightSource = rememberLightSource()
    Column(
        modifier
            .fillMaxWidth()
            .drawBehind {
                val r = 16.dp.toPx() * scale
                drawCssShadow(Color.Black.copy(alpha = if (colors.isDark) 0.45f else 0.12f), 24.dp, r, dy = 8.dp)
            }
            .clip(shape)
            .then(glass ?: Modifier)
            .background(surface)
            .border(1.dp, outline, shape)
            .playSourceLight(lightSource, playing, 56.dp * scale, MINI_LIGHT_ALPHA, 48.dp * scale),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(56.dp * scale)
                .padding(end = 6.dp * scale),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(14.dp * scale))
                    .clickable(role = Role.Button, onClick = onOpen)
                    .semantics { contentDescription = labels.open }
                    .padding(start = 8.dp * scale, end = 6.dp * scale),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                artwork(Modifier.size(40.dp * scale).clip(RoundedCornerShape(8.dp * scale)))
                Spacer(Modifier.width(10.dp * scale))
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        style = TextStyle(fontFamily = Manrope, fontSize = 13.sp * scale, lineHeight = 17.sp * scale, fontWeight = FontWeight(650), letterSpacing = (-0.01).sp),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(1.dp))
                    Text(
                        podcastName,
                        style = TextStyle(fontFamily = Manrope, fontSize = 11.5.sp * scale, lineHeight = 15.sp * scale, fontWeight = FontWeight(550)),
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (onSeekBack != null) MiniSeekButton(seekBackSeconds, forward = false, labels.seekBack, onSeekBack, scale)
            Box(Modifier.lightEmitter(lightSource)) {
                MiniPlayPause(playing, buffering, enabled, if (playing) labels.pause else labels.play, onPlayPause, scale)
            }
            if (onSeekForward != null) MiniSeekButton(seekForwardSeconds, forward = true, labels.seekForward, onSeekForward, scale)
            Spacer(Modifier.width(4.dp * scale))
            MiniRoundButton(labels.queue, onQueue, scale) {
                Icon(NookIcons.UpNext, null, tint = colors.textSecondary, modifier = Modifier.size(18.dp * scale))
            }
        }
        Canvas(Modifier.fillMaxWidth().height(2.5.dp * scale)) {
            val y = size.height / 2f
            val end = size.width * progress.coerceIn(0f, 1f)
            drawLine(colors.track, Offset(0f, y), Offset(size.width, y), size.height)
            if (end > 0f) {
                drawLine(colors.trackFill, Offset(0f, y), Offset(end, y), size.height)
                // Micro thumb: 6 dp lens with a 0.75 dp light rim.
                drawCircle(if (colors.isDark) Color(0xFFF1F5F9) else Color.White, radius = 3.dp.toPx() * scale, center = Offset(end, y))
                drawCircle(colors.trackFill, radius = 2.25.dp.toPx() * scale, center = Offset(end, y))
            }
        }
    }
}

@Composable
private fun MiniPlayPause(playing: Boolean, buffering: Boolean, enabled: Boolean, label: String, onClick: () -> Unit, scale: Float) {
    val colors = nook
    val interaction = remember { MutableInteractionSource() }
    val pressed = pressScale(interaction)
    Box(
        Modifier
            .size(48.dp * scale)
            .clickable(interaction, indication = null, enabled = enabled && !buffering, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(38.dp * scale).scale(pressed).background(colors.accent, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            // The same buffering as the player's Play, at the disc's size (design audit 5.3).
            Box(Modifier.alpha(if (buffering) BUFFERING_GLYPH_ALPHA else 1f)) { PlayPauseGlyph(playing, colors.onAccent, 38.dp * scale) }
            if (buffering) BufferingArc(colors.onAccent, 38.dp * scale, scale * MINI_ARC_SCALE)
        }
    }
}

@Composable
private fun MiniSeekButton(seconds: Int, forward: Boolean, label: String, onClick: () -> Unit, scale: Float) {
    val colors = nook
    MiniRoundButton(label, onClick, scale) {
        Icon(
            androidx.compose.ui.res.painterResource(seekIconRes(forward, seconds)),
            null,
            tint = colors.textPrimary,
            modifier = Modifier.size(32.dp * scale),
        )
    }
}

@Composable
private fun MiniRoundButton(label: String, onClick: () -> Unit, scale: Float, content: @Composable () -> Unit) {
    val colors = nook
    val interaction = remember { MutableInteractionSource() }
    val isPressed by interaction.collectIsPressedAsState()
    Box(
        Modifier
            .size(48.dp * scale)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(38.dp * scale)
                .background(if (isPressed) colors.accent.copy(alpha = 0.08f) else Color.Transparent, CircleShape),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

private const val MINI_LIGHT_ALPHA = 0.16f

/**
 * The screen dimmed behind a card that wants the eye (wish 11.12.2026: on dark Winter the source card
 * melted into the scene and a newcomer could not tell where to look). Only while [visible]; a tap on
 * it calls [onDismiss]. The card itself lives in its own window above, so it is never dimmed. Play and its
 * light stay at full strength through [spotlight] (DEC-082); they take no touch there.
 */
@Composable
fun NookFocusScrim(visible: Boolean, onDismiss: () -> Unit, modifier: Modifier = Modifier, spotlight: PlaySpotlight? = null) {
    val colors = LocalNookastColors.current
    val taps = remember { MutableInteractionSource() }
    val shown by animateFloatAsState(if (visible) 1f else 0f, NookMotion.standard(), label = "focusScrim")
    // In the composition, not in an effect: an effect's write reaches Play's own layer a frame late, so Play
    // vanished for a frame when the dim went and glowed twice when it came back (review of afa48c9).
    spotlight?.lit = shown > 0f
    if (shown == 0f) return
    val ink = focusInk(colors)
    Box(
        modifier
            .fillMaxSize()
            .drawBehind { drawRect(ink, alpha = shown) }
            .then(
                if (visible) {
                    Modifier.clickable(interactionSource = taps, indication = null, onClick = onDismiss)
                } else {
                    Modifier
                },
            ),
    ) {
        if (spotlight != null) PlayAboveDim(spotlight)
    }
}
