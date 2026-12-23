package ru.e1173.nookast.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import ru.e1173.nookast.designsystem.NookType.scaled

/**
 * A card that rises from the bottom over the dimmed screen (DEC-083), floating like the app's other cards:
 * the theme's surface, its outline and shadow, a grabber. It closes by a swipe down, Back or a tap outside.
 * [content] gets `close`, which lowers the card and then runs what it was given.
 *
 * On a phone it is a sheet from edge to edge (DEC-098). On a wide screen the card floats, over [pane], the part
 * of the window it belongs to, when there is one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NookBottomCard(
    title: String,
    subtitle: String,
    onDismiss: () -> Unit,
    pane: Rect? = null,
    scale: Float = 1f,
    leading: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.(close: (then: () -> Unit) -> Unit) -> Unit,
) {
    val colors = LocalNookastColors.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val close: (() -> Unit) -> Unit = { then ->
        scope.launch { sheet.hide() }.invokeOnCompletion {
            if (!sheet.isVisible) {
                onDismiss()
                then()
            }
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        sheetMaxWidth = androidx.compose.ui.unit.Dp.Unspecified,
        // The card draws its own surface: the sheet is only the thing that moves.
        shape = RectangleShape,
        containerColor = Color.Transparent,
        contentColor = colors.textPrimary,
        tonalElevation = 0.dp,
        scrimColor = focusInk(colors),
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        InterfaceScaled {
            val density = LocalDensity.current
            val window = LocalWindowInfo.current.containerSize
            val maxHeight = with(density) { window.height.toDp() } - SCREEN_MARGIN
            // The empty room beside and above the card belongs to the dim: a tap there closes it.
            Box(
                Modifier
                    .fillMaxWidth()
                    .clickable(remember { MutableInteractionSource() }, indication = null) { close {} }
                    .padding(top = FloatingShadowMargin.Top),
            ) {
                val attached = pane == null && with(density) { window.width.toDp() } < PHONE_WIDTH
                val place = if (attached) {
                    Modifier.fillMaxWidth()
                } else if (pane == null) {
                    Modifier.padding(horizontal = 8.dp).fillMaxWidth()
                } else {
                    with(density) {
                        val width = minOf(pane.width.toDp() - 8.dp, MAX_WIDTH * scale)
                        Modifier.offset(x = pane.left.toDp() + (pane.width.toDp() - width) / 2).width(width)
                    }
                }
                NookBottomCardSurface(
                    title,
                    subtitle,
                    if (attached) place.intoEdge(NookShapes.xlRadius).heightIn(max = maxHeight) else place.navigationBarsPadding().padding(bottom = 12.dp).heightIn(max = maxHeight),
                    scale,
                    leading,
                ) {
                    content(close)
                    if (attached) Spacer(Modifier.navigationBarsPadding().height(NookShapes.xlRadius + 14.dp))
                }
            }
        }
    }
}

/** The lower corners of an attached card go under the edge of the screen. */
private fun Modifier.intoEdge(radius: Dp): Modifier = layout { measurable, constraints ->
    val card = measurable.measure(constraints)
    layout(card.width, (card.height - radius.roundToPx()).coerceAtLeast(0)) { card.place(0, 0) }
}

/** The card itself: the grabber and the title stay, the rest scrolls when the screen is short. */
@Composable
internal fun NookBottomCardSurface(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
    leading: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalNookastColors.current
    Column(
        modifier
            .floatingShadow(NookShapes.xlRadius)
            .nookCard(radius = NookShapes.xlRadius)
            .clickable(remember { MutableInteractionSource() }, indication = null) {}
            .padding(horizontal = 20.dp * scale),
    ) {
        Box(
            Modifier
                .padding(top = 8.dp)
                .align(Alignment.CenterHorizontally)
                .size(36.dp, 4.dp)
                .background(colors.textSecondary.copy(alpha = GRABBER_ALPHA), CircleShape),
        )
        Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(12.dp * scale), Alignment.CenterVertically) {
            leading?.invoke()
            Column {
                Text(
                    title,
                    Modifier.semantics { heading() },
                    style = NookType.sectionTitle.scaled(scale),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(subtitle, style = NookType.bodySmall.scaled(scale), color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(16.dp * scale))
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            content()
            Spacer(Modifier.height(10.dp * scale))
        }
    }
}

private const val GRABBER_ALPHA = 0.35f
private val MAX_WIDTH = 480.dp
private val PHONE_WIDTH = 600.dp

/** What stays clear above the tallest card, as with the source card (BL-037). */
private val SCREEN_MARGIN = 72.dp
