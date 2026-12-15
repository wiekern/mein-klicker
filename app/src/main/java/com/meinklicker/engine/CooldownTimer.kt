package com.meinklicker.engine

import com.meinklicker.data.CooldownSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class CooldownCue { EARLY, READY }

data class CooldownTick(val seconds: Int, val total: Int)

/** 主线程调用。只保留本轮的时长和截止点，浮窗重新挂载不会触发提醒。 */
class CooldownTimer(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val signal: (CooldownCue?) -> Unit,
) {
    private val current = MutableStateFlow<CooldownTick?>(null)
    val tick = current.asStateFlow()
    private var job: Job? = null
    private var deadline = 0L

    fun toggle(settings: CooldownSettings) {
        val time = now()
        val cancelOnly = current.value != null && time < deadline
        cancel()
        if (cancelOnly) return
        deadline = time + settings.seconds * 1000L
        current.value = CooldownTick(settings.seconds, settings.seconds)
        job = scope.launch {
            var warned = false
            while (true) {
                val left = deadline - now()
                if (left <= 0) break
                current.value = CooldownTick(((left + 999) / 1000).toInt(), settings.seconds)
                if (!warned && left <= settings.advance * 1000L) {
                    warned = true
                    signal(CooldownCue.EARLY)
                }
                delay((left - 1) % 1000 + 1)
            }
            current.value = null
            signal(CooldownCue.READY)
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        current.value = null
        signal(null)
    }
}
