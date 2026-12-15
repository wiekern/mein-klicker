package com.meinklicker.engine

import com.meinklicker.data.CooldownSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CooldownTimerTest {
    private val events = mutableListOf<CooldownCue>()
    private val settings = CooldownSettings(seconds = 60, advance = 5)

    @Test fun oneShotAndTimeSnapshot() = runTest {
        val timer = CooldownTimer(backgroundScope, { testScheduler.currentTime }) { it?.let(events::add) }
        timer.toggle(settings)
        val next = settings.copy(seconds = 1, advance = 0)
        advanceTimeBy(54_999)
        assertEquals(6, timer.tick.value?.seconds)
        assertTrue(events.isEmpty())
        advanceTimeBy(5_001)
        assertEquals(listOf(CooldownCue.EARLY), events)
        runCurrent()
        assertNull(timer.tick.value)
        timer.toggle(next)
        assertEquals(1, timer.tick.value?.total)
        advanceTimeBy(90_000)
        assertEquals(listOf(CooldownCue.EARLY, CooldownCue.READY, CooldownCue.READY), events)
    }

    @Test fun cancelAndRestart() = runTest {
        val timer = CooldownTimer(backgroundScope, { testScheduler.currentTime }) { it?.let(events::add) }
        timer.toggle(settings)
        advanceTimeBy(50_000)
        timer.toggle(settings)
        assertNull(timer.tick.value)
        timer.toggle(settings)
        advanceTimeBy(11_000)
        assertTrue(events.isEmpty())
        timer.cancel()
        advanceTimeBy(80_000)
        assertTrue(events.isEmpty())
    }

    @Test fun lateWakeSkipsExpiredWarning() = runTest {
        var time = 0L
        val timer = CooldownTimer(backgroundScope, { time }) { it?.let(events::add) }
        timer.toggle(settings)
        runCurrent()
        time = 61_000
        advanceTimeBy(1001)
        assertEquals(listOf(CooldownCue.READY), events)
        assertNull(timer.tick.value)
    }
}
