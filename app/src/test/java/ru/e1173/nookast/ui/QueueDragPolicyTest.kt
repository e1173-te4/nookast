package ru.e1173.nookast.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class QueueDragPolicyTest {
    private val targets = listOf(
        QueueDragTarget(index = 2, centerY = 100f),
        QueueDragTarget(index = 3, centerY = 200f),
        QueueDragTarget(index = 4, centerY = 300f),
        QueueDragTarget(index = 5, centerY = 400f),
    )

    @Test
    fun pointerCanCrossSeveralRowsInOneMovement() {
        assertEquals(
            4,
            queueDragTargetIndex(
                pointerCenterY = 390f,
                visibleTargets = targets,
                currentIndex = 2,
            ),
        )
    }

    @Test
    fun pointerAtVisibleEdgesSelectsFirstOrLastTarget() {
        assertEquals(2, queueDragTargetIndex(0f, targets, currentIndex = 4))
        assertEquals(5, queueDragTargetIndex(500f, targets, currentIndex = 3))
    }

    @Test
    fun aRowIsPassedOnlyAfterItsCentre() {
        // Just short of the next row's centre: stay; this is what stopped the swap-back jitter.
        assertEquals(3, queueDragTargetIndex(290f, targets, currentIndex = 3))
        assertEquals(4, queueDragTargetIndex(310f, targets, currentIndex = 3))
        assertEquals(3, queueDragTargetIndex(110f, targets, currentIndex = 3))
        assertEquals(2, queueDragTargetIndex(90f, targets, currentIndex = 3))
    }

    @Test
    fun aRowIsPassedWhenItsEdgeCrossesTheCentre() {
        assertEquals(3, queueDragTargetIndex(240f, targets, currentIndex = 3, halfHeight = 50f))
        assertEquals(4, queueDragTargetIndex(255f, targets, currentIndex = 3, halfHeight = 50f))
        // After the swap the neighbour lies a row higher, so the same place does not swap back.
        val after = listOf(QueueDragTarget(3, 200f), QueueDragTarget(4, 300f))
        assertEquals(4, queueDragTargetIndex(255f, after, currentIndex = 4, halfHeight = 50f))
    }

    @Test
    fun aTremblingFingerDoesNotSwapBack() {
        val before = listOf(QueueDragTarget(3, 200f), QueueDragTarget(4, 300f))
        assertEquals(3, queueDragTargetIndex(255f, before, currentIndex = 3, halfHeight = 50f, slack = 6f))
        assertEquals(4, queueDragTargetIndex(257f, before, currentIndex = 3, halfHeight = 50f, slack = 6f))
        // The neighbour lies a row higher now: a few pixels back change nothing, a real way back does.
        val after = listOf(QueueDragTarget(3, 200f), QueueDragTarget(4, 300f))
        assertEquals(4, queueDragTargetIndex(245f, after, currentIndex = 4, halfHeight = 50f, slack = 6f))
        assertEquals(3, queueDragTargetIndex(243f, after, currentIndex = 4, halfHeight = 50f, slack = 6f))
    }

    @Test
    fun missingLayoutKeepsCurrentIndex() {
        assertEquals(3, queueDragTargetIndex(250f, emptyList(), currentIndex = 3))
    }
}
