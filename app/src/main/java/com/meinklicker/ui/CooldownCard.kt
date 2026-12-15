package com.meinklicker.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.meinklicker.AppContainer
import com.meinklicker.engine.CooldownCue
import com.meinklicker.overlay.CooldownDial
import kotlin.math.roundToInt

@Composable
internal fun CooldownCard(container: AppContainer) {
    val store = container.cooldown
    val options by store.settings.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("技能冷却提醒", style = MaterialTheme.typography.titleMedium)
                val early = if (options.advance == 0) "无提前提醒" else "提前 ${options.advance} 秒"
                Text("${options.seconds} 秒 · $early", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { editing = true }) { Text("冷却设置") }
            Switch(options.enabled, { value -> store.update { it.copy(enabled = value) } },
                Modifier.semantics { contentDescription = "显示冷却按钮" })
        }
    }
    if (!editing) return
    val feedback = container.cooldownFeedback
    val highlight by feedback.highlight.collectAsStateWithLifecycle()
    DisposableEffect(feedback) { onDispose { feedback.stopPreview() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { feedback.stopPreview() }
    var duration by rememberSaveable { mutableStateOf(options.seconds.toString()) }
    var early by rememberSaveable { mutableStateOf(options.advance.toString()) }
    fun saveTimes() {
        store.update { it.withTimes(duration, early) ?: it }
    }
    val valid = options.withTimes(duration, early) != null
    AlertDialog(
        onDismissRequest = { editing = false },
        title = { Text("技能冷却提醒") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val badDuration = duration.toIntOrNull()?.let { it !in 1..600 } ?: true
                    SecondsField("冷却（秒）", duration, badDuration) { duration = it; saveTimes() }
                    SecondsField("提前（秒）", early, !badDuration && !valid) { early = it; saveTimes() }
                }
                Text(if (valid) "冷却 1～600 秒，提前 0 秒为关闭" else "冷却需为 1～600 的整数，提前量须非负且小于冷却时间",
                    color = if (valid) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(80.dp), contentAlignment = Alignment.Center) {
                        AndroidView(factory = { CooldownDial(it) }, modifier = Modifier.size(options.sizeDp.dp),
                            update = { it.render(options, null, highlight) })
                    }
                    Column {
                        Text("大小  ${options.sizeDp} dp")
                        Slider(options.sizeDp.toFloat(), { v -> store.update { it.copy(sizeDp = v.roundToInt()) } },
                            valueRange = 36f..80f, steps = 10)
                        Text("不透明度  ${options.opacity}%")
                        Slider(options.opacity.toFloat(), { v -> store.update { it.copy(opacity = v.roundToInt()) } },
                            valueRange = 30f..100f, steps = 13)
                    }
                }
                Option("锁定按钮位置", options.locked) { v -> store.update { it.copy(locked = v) } }
                Option("声音提醒", options.sound) { v -> store.update { it.copy(sound = v) } }
                Option("振动提醒", options.vibrate) { v -> store.update { it.copy(vibrate = v) } }
                Option("闪烁提醒", options.flash) { v -> store.update { it.copy(flash = v) } }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(onClick = { feedback.play(CooldownCue.EARLY, test = true) }) { Text("测试提前提醒") }
                    TextButton(onClick = { feedback.play(CooldownCue.READY, test = true) }) { Text("测试到时提醒") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { editing = false }, enabled = valid) { Text("完成") } },
    )
}

@Composable
private fun RowScope.SecondsField(label: String, value: String, invalid: Boolean, onEdit: (String) -> Unit) {
    OutlinedTextField(value, onEdit, Modifier.weight(1f), label = { Text(label) }, isError = invalid,
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}

@Composable
private fun Option(label: String, value: Boolean, update: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(value, update, Modifier.semantics { contentDescription = label })
    }
}
