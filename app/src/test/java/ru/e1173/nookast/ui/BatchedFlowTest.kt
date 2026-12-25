package ru.e1173.nookast.ui

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BatchedFlowTest {
    @Test
    fun `a burst of writes reaches the screen as the first and the last`() = runTest {
        val seen = mutableListOf<Pair<Long, Int>>()
        flow {
            for (write in 1..10) {
                emit(write)
                delay(30)
            }
            delay(1_000)
        }.batched(500) { _, _ -> false }.collect { seen += currentTime to it }

        assertEquals(listOf(0L to 1, 500L to 10), seen)
    }

    @Test
    fun `what the listener did does not wait`() = runTest {
        val seen = mutableListOf<Pair<Long, Int>>()
        flow {
            emit(1)
            delay(100)
            emit(2)
            delay(100)
            emit(-3)
            delay(1_000)
        }.batched(500) { _, next -> next < 0 }.collect { seen += currentTime to it }

        assertEquals(listOf(0L to 1, 200L to -3), seen)
    }

    @Test
    fun `a value held when the source ends is not lost`() = runTest {
        val seen = mutableListOf<Int>()
        flow {
            emit(1)
            emit(2)
        }.batched(500) { _, _ -> false }.collect { seen += it }

        assertEquals(listOf(1, 2), seen)
    }
}
