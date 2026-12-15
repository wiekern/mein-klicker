package com.meinklicker.engine

import com.meinklicker.data.CooldownSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

interface CueOutput {
    fun tone(on: Boolean)
    fun vibrate(on: Boolean)
}

class CooldownFeedback(
    private val scope: CoroutineScope,
    private val settings: StateFlow<CooldownSettings>,
    private val output: CueOutput,
) {
    private var job: Job? = null
    private var preview = false
    private val light = MutableStateFlow<CooldownCue?>(null)
    val highlight = light.asStateFlow()

    init {
        scope.launch {
            settings.collect {
                if (!it.sound) output.tone(false)
                if (!it.vibrate) output.vibrate(false)
                if (!it.flash) light.value = null
            }
        }
    }

    fun play(cue: CooldownCue?, test: Boolean = false) {
        if (test && !preview && job?.isActive == true) return
        job?.cancel()
        stopPulse()
        preview = test
        if (cue == null) return
        job = scope.launch {
            repeat(if (cue == CooldownCue.READY) 2 else 1) { index ->
                if (index > 0) delay(130)
                val channels = settings.value
                if (channels.flash) light.value = cue
                if (channels.vibrate) output.vibrate(true)
                if (channels.sound) output.tone(true)
                delay(180)
                stopPulse()
            }
        }
    }

    fun stopPreview() {
        if (preview) play(null)
    }

    private fun stopPulse() {
        light.value = null
        output.tone(false)
        output.vibrate(false)
    }
}
