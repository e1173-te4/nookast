package ru.e1173.nookast.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.designsystem.NookMotion
import ru.e1173.nookast.designsystem.rememberReducedMotion

/** The way home of a row the finger has let go of: [away] of the distance is left, [push] is what the throw adds. */
private class RowFlight(val from: Float, val lift: Float) {
    val away = Animatable(1f)
    val push = Animatable(0f)
}

/**
 * Up Next's row under the finger (user, 24.12.2026). It rises where it lies, follows the finger without a jump,
 * and when let go flies to its place on a spring that carries on the finger's speed. A row in flight can be
 * caught again, and another one may be taken meanwhile.
 */
@Stable
internal class QueueDrag(private val list: LazyListState, private val scope: CoroutineScope, private val reduced: Boolean) {
    var heldId by mutableStateOf<Int?>(null)
        private set

    /** The middle of the held row, in the list's coordinates. */
    var center by mutableFloatStateOf(0f)
        private set
    private var rise by mutableStateOf(Animatable(0f))
    private val flights = mutableStateMapOf<Int, RowFlight>()

    fun floats(id: Int): Boolean = id == heldId || id in flights

    private fun placeOf(id: Int): Float? = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }?.let { it.offset + it.size / 2f }

    /** False when another row is in the hand already. */
    fun start(id: Int): Boolean {
        if (heldId != null) return false
        val lift = lift(id)
        center = (placeOf(id) ?: return false) + translation(id)
        flights.remove(id)
        rise = Animatable(if (reduced) 1f else lift)
        heldId = id
        if (!reduced) scope.launch { rise.animateTo(1f, NookMotion.spatial()) }
        return true
    }

    fun dragBy(id: Int, delta: Float) {
        if (id != heldId) return
        val area = list.layoutInfo
        center = (center + delta).coerceIn(area.viewportStartOffset.toFloat(), area.viewportEndOffset.toFloat())
    }

    /** Let go at [velocity], in pixels a second. */
    fun release(velocity: Float = 0f) {
        val id = heldId ?: return
        heldId = null
        if (reduced) return
        val flight = RowFlight(center, rise.value)
        flights[id] = flight
        scope.launch {
            // Two springs of one kind add up to the one with both the distance and the speed. The distance is read
            // from the layout in every frame, so a swap made just before the release needs no special case.
            joinAll(
                launch { flight.away.animateTo(0f, NookMotion.settle()) },
                launch { flight.push.animateTo(0f, NookMotion.settle(), velocity.coerceIn(-MAX_THROW, MAX_THROW)) },
            )
            if (flights[id] === flight) flights.remove(id)
        }
    }

    /** Read in the layer phase, after this frame's layout: composition would see the frame before (APK-3.4 review). */
    fun translation(id: Int): Float {
        // Before the layout is read: a row at rest must not follow the scrolling list.
        if (!floats(id)) return 0f
        val place = placeOf(id) ?: return 0f
        if (id == heldId) return center - place
        val flight = flights[id] ?: return 0f
        return (flight.from - place) * flight.away.value + flight.push.value
    }

    /** 0 in the list, 1 in the hand. */
    fun lift(id: Int): Float = when {
        id == heldId -> rise.value
        else -> flights[id]?.let { it.lift * it.away.value.coerceIn(0f, 1f) } ?: 0f
    }

    private companion object {
        const val MAX_THROW = 4_000f
    }
}

@Composable
internal fun rememberQueueDrag(list: LazyListState): QueueDrag {
    val scope = rememberCoroutineScope()
    val reduced = rememberReducedMotion()
    return remember(list, scope, reduced) { QueueDrag(list, scope, reduced) }
}

/**
 * The order a drop has left on screen until the queue itself has it: the move is written in the background, and
 * for a few frames the queue still answers with the old order. [stale] are the orders known to be older.
 */
internal class DroppedOrder(val ids: List<Int>, val stale: Set<List<Int>>)

/** [entries] as the screen shows them after a drop; null once the queue's own order is the one to show. */
internal fun DroppedOrder.applyTo(entries: List<QueueListEntry>): List<QueueListEntry>? {
    if (entries.map(QueueListEntry::episodeId) !in stale) return null
    val byId = entries.associateBy(QueueListEntry::episodeId)
    val shown = ids.mapNotNull(byId::get).toMutableList()
    // Added while the row was held: right after the row it follows in the queue.
    entries.forEachIndexed { index, entry ->
        if (entry.episodeId !in ids) shown.add(entries.getOrNull(index - 1)?.let { shown.indexOf(it) + 1 } ?: 0, entry)
    }
    return shown
}

/** How long a drop waits for the queue before the screen goes back to what the queue says. */
internal const val DROP_WAIT_MS = 3_000L
