package com.meinklicker.service

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.VibrationEffect
import android.os.Vibrator
import com.meinklicker.engine.CueOutput

internal class AndroidCueOutput(context: Context) : CueOutput {
    @Suppress("DEPRECATION")
    private val vibrator = context.getSystemService(Vibrator::class.java)
    private var player: ToneGenerator? = null
    private var vibrating = false

    override fun tone(on: Boolean) {
        runCatching {
            if (on) {
                player = ToneGenerator(AudioManager.STREAM_MUSIC, 75)
                player?.startTone(ToneGenerator.TONE_PROP_BEEP, 100)
            } else {
                player?.release()
                player = null
            }
        }
    }

    override fun vibrate(on: Boolean) {
        if (on == vibrating) return
        runCatching {
            if (on) vibrator?.vibrate(VibrationEffect.createOneShot(90, VibrationEffect.DEFAULT_AMPLITUDE))
            else vibrator?.cancel()
            vibrating = on
        }
    }
}
