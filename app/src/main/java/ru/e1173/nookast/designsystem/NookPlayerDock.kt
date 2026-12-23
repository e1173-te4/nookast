package ru.e1173.nookast.designsystem

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow

enum class DockDownloadState { IDLE, DOWNLOADING, DOWNLOADED }

/** «Not going to listen» in the dock. While [returning] is set, its place holds the way back. */
@Immutable
class DockShelf(
    val label: String,
    val enabled: Boolean,
    val onClick: () -> Unit,
    val returning: DockReturn? = null,
)

/** The offer to bring the episode back: it melts until [untilMs] on the clock since boot, [totalMs] long. */
@Immutable
class DockReturn(val label: String, val untilMs: Long, val totalMs: Long, val onClick: () -> Unit)

/**
 * The player's dock (DEC-098): five bare icons, lit by Play. As before it is the second, weaker reflection
 * of Play: a cone from above, a bright top edge, a glow under it, all dimming on a pause and catching the
 * wave of a tap. The same light tints each icon: warmer nearer to Play and on the side that faces it.
 * A name shows on a long press; TalkBack reads it. The boost takes the dock over while it is set.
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
    boost: DockBoost? = null,
    /** Null where the server has no such mark. */
    shelf: DockShelf? = null,
    moreLabel: String = "",
    onMore: (() -> Unit)? = null,
    /** Where the dock stands in the window. */
    onBoundsInWindow: (Rect) -> Unit = {},
    /** Where the shelf stands in the window: the cover flies there. */
    onShelfBounds: (Rect) -> Unit = {},
) {
    val colors = LocalNookastColors.current
    val playLight = LocalPlayLight.current
    val light = { playLight?.reflection(PlayLightDelay.DOCK) ?: 1f }
    Box(
        modifier
            .fillMaxWidth()
            .onGloballyPositioned { onBoundsInWindow(it.boundsInWindow()) }
            .dockPlate(colors, scale, light)
            .height(DOCK_HEIGHT * scale),
    ) {
        // The boost button gets the focus back from the panel it opened.
        val boostFocus = remember { FocusRequester() }
        var boostWasOpen by remember { mutableStateOf(false) }
        val focusGuided = rememberFocusGuided()
        LaunchedEffect(boost?.expanded) {
            val closed = boostWasOpen && boost?.expanded == false
            boostWasOpen = boost?.expanded == true
            if (closed && focusGuided()) {
                // The button is laid out a frame after the panel begins to leave.
                withFrameNanos { }
                boostFocus.requestFocus()
            }
        }
        // DEC-083: the dock turns into the boost and back in its own place, at its own height.
        AnimatedContent(
            targetState = boost?.expanded == true,
            transitionSpec = { fadeIn(NookMotion.fast()) togetherWith fadeOut(NookMotion.fast()) },
            contentAlignment = Alignment.Center,
            label = "dock boost",
        ) { boosting ->
            if (boosting && boost != null) {
                DockBoostPanel(boost, scale, Modifier.fillMaxSize())
                return@AnimatedContent
            }
            val haptics = rememberNookHaptics()
            val count = 2 + listOfNotNull(boost, shelf, onMore).size
            var at = 0
            Row(Modifier.fillMaxSize(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                val downloadPlace = DockPlace(at++, count)
                DockCell(downloadLabel, downloadEnabled, onDownload, scale) {
                    if (downloadState == DockDownloadState.DOWNLOADING) {
                        DownloadRing(downloadProgress, scale)
                    } else {
                        DockGlyph(NookIcons.Download, downloadPlace, scale, light, on = if (downloadState == DockDownloadState.DOWNLOADED) DockGlow.GREEN else null)
                    }
                }
                if (boost != null) {
                    val place = DockPlace(at++, count)
                    DockCell(
                        boost.label,
                        enabled = true,
                        onClick = { boost.onExpandedChange(true) },
                        scale = scale,
                        modifier = Modifier
                            .alpha(if (boost.unavailable == null) 1f else DISABLED)
                            .focusRequester(boostFocus)
                            // A clickable takes no focus in touch mode, and TalkBack works in it.
                            .focusProperties { canFocus = true },
                        clickLabel = boost.openLabel,
                        state = boost.unavailable ?: boost.valueText,
                    ) {
                        DockGlyph(NookIcons.VolumeBoost, place, scale, light, on = if (boost.valueDb > 0) DockGlow.ACCENT else null, glass = NookIcons.VolumeGlass)
                    }
                }
                if (shelf != null) {
                    val place = DockPlace(at++, count)
                    val back = shelf.returning
                    // A tap meant for the offer that has just run out must not take the next episode as well.
                    val quietUntil = remember { mutableLongStateOf(0L) }
                    if (back != null) SideEffect { quietUntil.longValue = back.untilMs + AFTER_OFFER_MS }
                    DockCell(
                        back?.label ?: shelf.label,
                        enabled = back != null || shelf.enabled,
                        onClick = {
                            val now = SystemClock.elapsedRealtime()
                            if (back != null) {
                                haptics.confirm()
                                quietUntil.longValue = 0L
                                back.onClick()
                            } else if (now !in quietUntil.longValue - AFTER_OFFER_MS until quietUntil.longValue) {
                                haptics.confirm()
                                shelf.onClick()
                            }
                        },
                        scale = scale,
                        modifier = Modifier
                            .onGloballyPositioned { onShelfBounds(it.boundsInWindow()) }
                            .then(if (back != null) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
                    ) {
                        AnimatedContent(
                            back,
                            contentKey = { it?.untilMs },
                            transitionSpec = {
                                (fadeIn(NookMotion.standard()) + scaleIn(NookMotion.spatial(), RETURN_FROM)) togetherWith
                                    (fadeOut(NookMotion.fast()) + scaleOut(NookMotion.standard(), RETURN_FROM))
                            },
                            contentAlignment = Alignment.Center,
                            label = "dock return",
                        ) { offer ->
                            Box(Modifier.size(RETURN_ROOM * scale), contentAlignment = Alignment.Center) {
                                if (offer != null) ReturnDisc(offer, scale) else DockGlyph(NookIcons.Shelf, place, scale, light, glass = NookIcons.ShelfGlass, size = SHELF)
                            }
                        }
                    }
                }
                val playedPlace = DockPlace(at++, count)
                // Marking played is confirmed by touch (design audit 4.4).
                DockCell(playedLabel, !played, { haptics.confirm(); onPlayed() }, scale, dimmed = false) {
                    DockGlyph(NookIcons.Check, playedPlace, scale, light, on = if (played) DockGlow.GREEN else null)
                }
                if (onMore != null) {
                    val place = DockPlace(at, count)
                    DockCell(moreLabel, enabled = true, onMore, scale) { DockGlyph(NookIcons.MoreDots, place, scale, light) }
                }
            }
        }
    }
}

/** Which of the dock's equal cells: what the light needs to know. */
private class DockPlace(val index: Int, val count: Int) {
    /** From the dock's middle, under Play: −1 at its left end, 1 at the right one. */
    val side: Float get() = (index + 0.5f) / count * 2f - 1f
}

private enum class DockGlow { GREEN, ACCENT }

/** The plate with Play's light on it: the cone, the edge and the glow the dock always had, in the chapter pill's shape. */
private fun Modifier.dockPlate(colors: NookastColors, scale: Float, light: () -> Float): Modifier {
    val shape = RoundedCornerShape(DOCK_RADIUS * scale)
    return this
        .drawBehind {
            // Night reference: box-shadow 0 -2px 16px accent .12, 0 4px 16px black .35.
            if (colors.isDark) {
                val r = DOCK_RADIUS.toPx() * scale
                drawCssShadow(Color.Black.copy(alpha = 0.35f), 16.dp, r, dy = 4.dp)
                drawCssShadow(colors.accent.copy(alpha = lit(0.12f * light())), 16.dp, r, dy = (-2).dp)
            }
        }
        .shadow(if (colors.isDark) 0.dp else 4.dp, shape, spotColor = colors.accent.copy(alpha = 0.10f), ambientColor = colors.accent.copy(alpha = 0.05f))
        .clip(shape)
        .background(colors.surface)
        .drawWithCache {
            // radial-gradient(circle at 50% -16px, accent .20 0%, accent .03 60%, surface 100%)
            // and border-top accent .45: the second, weaker reflection of Play.
            val cone = Brush.radialGradient(
                0f to colors.accent.copy(alpha = lit(0.20f * light())),
                0.60f to colors.accent.copy(alpha = lit(0.03f * light())),
                1f to Color.Transparent,
                center = Offset(size.width / 2f, -16.dp.toPx()),
                radius = hypot(size.width / 2f, size.height + 16.dp.toPx()),
            )
            val edge = Brush.verticalGradient(0f to colors.accent.copy(alpha = lit(0.45f * light())), 0.35f to colors.divider, 1f to colors.divider)
            onDrawBehind {
                if (colors.isDark) {
                    drawRect(cone)
                    drawRoundRect(
                        edge,
                        topLeft = Offset(0.5.dp.toPx(), 0.5.dp.toPx()),
                        size = Size(size.width - 1.dp.toPx(), size.height - 1.dp.toPx()),
                        cornerRadius = CornerRadius(DOCK_RADIUS.toPx() * scale),
                        style = Stroke(1.dp.toPx()),
                    )
                }
            }
        }
        .then(if (colors.isDark) Modifier else Modifier.border(1.dp, colors.surfaceOutline, shape))
}

/** A fifth of the dock at its whole height: the touch area is the cell, not the icon. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RowScope.DockCell(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    scale: Float,
    modifier: Modifier = Modifier,
    dimmed: Boolean = !enabled,
    clickLabel: String? = null,
    state: String? = null,
    icon: @Composable () -> Unit,
) {
    val colors = LocalNookastColors.current
    val interaction = remember { MutableInteractionSource() }
    val name = rememberTooltipState()
    val scope = rememberCoroutineScope()
    // The tooltip's own modifier goes to its content, so the share of the dock stands around it.
    Box(Modifier.weight(1f)) {
    TooltipBox(
        // Only a long press names the icon: left to itself the tooltip also comes with the focus and takes it.
        enableUserInput = false,
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip(containerColor = colors.surface, contentColor = colors.textPrimary) { Text(label, style = NookType.bodySmall) } },
        state = name,
    ) {
        Box(
            modifier
                .fillMaxWidth()
                .height(DOCK_HEIGHT * scale)
                .focusRing(NookShapes.m)
                .combinedClickable(
                    interaction,
                    indication = null,
                    enabled = enabled,
                    onClickLabel = clickLabel,
                    role = Role.Button,
                    onLongClick = { scope.launch { name.show() } },
                    onClick = onClick,
                )
                .semantics {
                    contentDescription = label
                    state?.let { stateDescription = it }
                }
                .nookPressable(interaction, NookPress.DISC)
                .alpha(if (dimmed) DISABLED else 1f),
            contentAlignment = Alignment.Center,
        ) { icon() }
    }
    }
}

/**
 * An icon in Play's light: its strokes run from warm on the side of Play to cool on the other, the further
 * from Play the cooler, with a faint halo at night. [on] is a state: green or the theme's colour, glowing.
 */
@Composable
private fun DockGlyph(icon: ImageVector, place: DockPlace, scale: Float, light: () -> Float, on: DockGlow? = null, glass: ImageVector? = null, size: Dp = GLYPH) {
    val colors = LocalNookastColors.current
    val tone = when (on) {
        DockGlow.GREEN -> colors.success
        DockGlow.ACCENT -> if (colors.isDark) colors.accentText else colors.accent
        null -> null
    }
    // How much of Play's light gets here, and from which side it comes.
    val share = 1f - FAR_LOSS * abs(place.side).pow(1.2f)
    Box(
        Modifier
            .size(size * scale)
            .drawBehind {
                val lit = lit(light() * share)
                val halo = tone?.copy(alpha = if (colors.isDark) 0.34f else 0.16f) ?: if (colors.isDark) colors.accent.copy(alpha = HALO * lit) else return@drawBehind
                val radius = this.size.minDimension * if (tone != null) 1.1f else 0.85f
                drawCircle(Brush.radialGradient(listOf(halo, halo.copy(alpha = 0f)), center, radius), radius)
            }
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val lit = lit(light() * share)
                val near: Color
                val away: Color
                if (tone != null) {
                    near = lerp(tone, Color.White, if (colors.isDark) 0.25f else 0f)
                    away = tone
                } else if (colors.isDark) {
                    val unlit = lerp(colors.textSecondary, colors.textPrimary, 0.55f)
                    near = lerp(unlit, lerp(colors.accent, Color.White, 0.22f), lit)
                    away = lerp(unlit, colors.textPrimary, lit)
                } else {
                    near = lerp(colors.accentText, colors.textPrimary, 0.15f)
                    away = colors.textPrimary
                }
                val x = -place.side
                val length = hypot(x, PLAY_ABOVE)
                val reach = Offset(x / length, -PLAY_ABOVE / length) * (this.size.minDimension * 0.42f)
                drawRect(Brush.linearGradient(listOf(near, away), center + reach, center - reach), blendMode = BlendMode.SrcIn)
            },
        contentAlignment = Alignment.Center,
    ) {
        if (glass != null) Icon(glass, null, Modifier.fillMaxSize().alpha(if (colors.isDark) 0.3f else 0.2f), tint = Color.White)
        Icon(icon, null, Modifier.fillMaxSize(), tint = Color.White)
    }
}

/** The ring of a download around the square that stops it. */
@Composable
private fun DownloadRing(progress: Float?, scale: Float) {
    val colors = LocalNookastColors.current
    Box(Modifier.size(26.dp * scale), contentAlignment = Alignment.Center) {
        if (progress == null) {
            CircularProgressIndicator(Modifier.fillMaxSize(), color = colors.accentText, strokeWidth = 2.4.dp * scale, trackColor = colors.accent.copy(alpha = 0.22f))
        } else {
            CircularProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxSize(),
                color = colors.accentText,
                strokeWidth = 2.4.dp * scale,
                trackColor = colors.accent.copy(alpha = 0.22f),
                gapSize = 0.dp,
            )
        }
        Box(Modifier.size(8.dp * scale).background(colors.textPrimary, RoundedCornerShape(2.dp * scale)))
    }
}

/** The one filled button of the dock: the way back, in a ring that melts with the time left. */
@Composable
private fun ReturnDisc(offer: DockReturn, scale: Float) {
    val colors = LocalNookastColors.current
    fun share() = ((offer.untilMs - SystemClock.elapsedRealtime()).toFloat() / offer.totalMs).coerceIn(0f, 1f)
    // By the clock, not by an animation: with animations off in the system it still tells the time left.
    val left = remember(offer.untilMs) { mutableFloatStateOf(share()) }
    LaunchedEffect(offer.untilMs) {
        while (left.floatValue > 0f) {
            kotlinx.coroutines.delay(RING_STEP_MS)
            left.floatValue = share()
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind {
                val stroke = 1.8.dp.toPx() * scale
                drawArc(
                    colors.accent,
                    startAngle = -90f,
                    sweepAngle = -360f * left.floatValue,
                    useCenter = false,
                    topLeft = Offset(stroke / 2f, stroke / 2f),
                    size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(36.dp * scale)
                .drawBehind { if (colors.isDark) drawCssShadow(colors.accent.copy(alpha = 0.45f), 18.dp, size.minDimension / 2f) }
                .background(Brush.verticalGradient(listOf(lerp(colors.accent, Color.White, if (colors.isDark) 0.18f else 0.08f), colors.accent)), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(NookIcons.TurnBack, null, Modifier.size(20.dp * scale), tint = colors.onAccent)
        }
    }
}

private val DOCK_HEIGHT = 48.dp
private val DOCK_RADIUS = 14.dp
private val GLYPH = 22.dp
private val SHELF = 25.dp
private val RETURN_ROOM = 44.dp
private const val AFTER_OFFER_MS = 1_000L

/** Less than two degrees of the ring at a step. */
private const val RING_STEP_MS = 32L
private const val RETURN_FROM = 0.6f

/** Play stands this far above the icons, in halves of the dock's width. */
private const val PLAY_ABOVE = 0.55f

/** The share of the light lost at the dock's ends (the mock's .62). */
private const val FAR_LOSS = 0.62f
private const val HALO = 0.20f
private const val DISABLED = 0.4f
