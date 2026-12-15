package com.meinklicker.overlay

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import com.meinklicker.R
import com.meinklicker.data.CooldownStore

internal fun cooldownPanel(context: Context, windows: OverlayManager, store: CooldownStore, close: () -> Unit): LinearLayout {
    val saved = store.settings.value
    var seconds = saved.seconds
    val title = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 18f
        setTextColor(Color.WHITE)
        text = context.getString(R.string.cooldown_panel_duration, seconds)
    }
    val lock = CheckBox(context).apply {
        text = "锁定按钮位置"
        setTextColor(Color.WHITE)
        isChecked = saved.locked
    }
    val row = LinearLayout(context)
    for (delta in listOf(-10, -5, -1, 1, 5, 10)) {
        val label = if (delta > 0) "+$delta" else delta.toString()
        row.addView(BarButton(context, label, windows.dp(42)) {
            seconds = (seconds + delta).coerceIn(saved.advance + 1, 600)
            title.text = context.getString(R.string.cooldown_panel_duration, seconds)
        }.apply { textSize = 15f })
    }
    val actions = LinearLayout(context).apply {
        addView(BarButton(context, "取消", windows.dp(44), close).apply { minWidth = windows.dp(100) })
        addView(BarButton(context, "确定", windows.dp(44)) {
            store.update { it.copy(seconds = seconds, locked = lock.isChecked) }
            close()
        }.apply { minWidth = windows.dp(100); setTextColor(0xFF55E6A4.toInt()) })
    }
    return LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        background = roundedBg(0xF0202730.toInt(), windows.dp(8).toFloat())
        val pad = windows.dp(8)
        setPadding(pad, pad, pad, pad)
        addView(title)
        addView(row)
        addView(lock)
        addView(actions)
    }
}
