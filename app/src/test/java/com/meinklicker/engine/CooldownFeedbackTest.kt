package com.meinklicker.engine

import com.meinklicker.data.CooldownSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CooldownFeedbackTest : CueOutput {
    private var tones = 0
    private var vibrations = 0
    override fun tone(on: Boolean) { if (on) tones++ }
    override fun vibrate(on: Boolean) { if (on) vibrations++ }

    @Test fun pulsesRespectSwitchesAndCancellation() = runTest {
        val options = MutableStateFlow(CooldownSettings())
        val feedback = CooldownFeedback(backgroundScope, options, this@CooldownFeedbackTest)
        feedback.play(CooldownCue.EARLY)
        runCurrent()
        assertEquals(CooldownCue.EARLY, feedback.highlight.value)
        advanceTimeBy(600)
        assertEquals(1, tones)
        assertEquals(1, vibrations)
        options.value = options.value.copy(sound = false, flash = false)
        feedback.play(CooldownCue.READY, test = true)
        runCurrent()
        assertNull(feedback.highlight.value)
        advanceTimeBy(600)
        assertEquals(1, tones)
        assertEquals(3, vibrations)
        options.value = CooldownSettings(vibrate = false)
        feedback.play(CooldownCue.READY)
        runCurrent()
        feedback.play(CooldownCue.EARLY, test = true)
        feedback.stopPreview()
        assertEquals(CooldownCue.READY, feedback.highlight.value)
        feedback.play(null)
        advanceTimeBy(600)
        assertNull(feedback.highlight.value)
        assertEquals(2, tones)
        assertEquals(3, vibrations)
    }
}
