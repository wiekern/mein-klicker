package com.meinklicker.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class CooldownPosition(val x: Int, val y: Int)

@Serializable
data class CooldownSettings(
    val enabled: Boolean = false,
    val seconds: Int = 60,
    val advance: Int = 0,
    val sizeDp: Int = 48,
    val opacity: Int = 70,
    val locked: Boolean = false,
    val sound: Boolean = true,
    val vibrate: Boolean = true,
    val flash: Boolean = true,
    val portrait: CooldownPosition? = null,
    val landscape: CooldownPosition? = null,
) {
    val valid: Boolean get() = seconds in 1..600 && advance in 0 until seconds &&
        sizeDp in 36..80 && opacity in 30..100

    fun withTimes(duration: String, early: String): CooldownSettings? {
        val s = duration.toIntOrNull() ?: return null
        val a = early.toIntOrNull() ?: return null
        return copy(seconds = s, advance = a).takeIf { it.valid }
    }
}

/** 同一条配置原子保存，避免调短倒计时时长时留下无效的提前量。 */
class CooldownStore(saved: String?, private val persist: (String) -> Unit) {
    private val current = MutableStateFlow(saved?.let {
        runCatching { Json.decodeFromString<CooldownSettings>(it) }.getOrNull()?.takeIf { it.valid }
    } ?: CooldownSettings())
    val settings = current.asStateFlow()

    fun update(change: (CooldownSettings) -> CooldownSettings) {
        val next = change(current.value)
        if (!next.valid || next == current.value) return
        persist(Json.encodeToString(next))
        current.value = next
    }
}
