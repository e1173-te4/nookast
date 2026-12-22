package ru.e1173.nookast.core.network

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** BL-029: when the lists say there is no internet. */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineStatusTest {
    @Test
    fun `a short hop between networks says nothing`() = runTest {
        val validated = MutableStateFlow(true)
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { offlineAfterSettling(validated).toList(seen) }
        validated.value = false
        advanceTimeBy(OFFLINE_SETTLE_MS - 1)
        validated.value = true
        advanceTimeBy(OFFLINE_SETTLE_MS * 2)
        assertEquals(listOf(false), seen)
    }

    @Test
    fun `a lost network shows after settling and its return shows at once`() = runTest {
        val validated = MutableStateFlow(true)
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { offlineAfterSettling(validated).toList(seen) }
        validated.value = false
        advanceTimeBy(OFFLINE_SETTLE_MS + 1)
        assertEquals(listOf(false, true), seen)
        validated.value = true
        advanceTimeBy(1)
        assertEquals(listOf(false, true, false), seen)
    }
}
