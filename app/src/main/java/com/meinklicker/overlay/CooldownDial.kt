package com.meinklicker.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import com.meinklicker.data.CooldownSettings
import com.meinklicker.engine.CooldownCue
import com.meinklicker.engine.CooldownTick
import kotlin.math.cos

internal class CooldownDial @JvmOverloads constructor(
    context: Context,
    private val handleTouch: ((MotionEvent) -> Boolean)? = null,
) : View(context) {
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val gesture = handleTouch ?: return super.onTouchEvent(event)
        if (gesture(event)) performClick()
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
        strokeCap = Paint.Cap.ROUND
    }
    private var tick: CooldownTick? = null
    private var cue: CooldownCue? = null
    private var label = ""
    private var pulse = false

    fun render(settings: CooldownSettings, state: CooldownTick?, highlight: CooldownCue?) {
        tick = state
        cue = highlight
        label = (state?.seconds ?: settings.seconds).toString()
        pulse = settings.flash && state != null && state.seconds <= 3
        alpha = settings.opacity / 100f
        contentDescription = if (state == null) "技能冷却，待命 $label 秒" else "技能冷却，剩余 $label 秒"
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val r = width.coerceAtMost(height) / 2f
        val state = tick
        val accent = when {
            cue == CooldownCue.EARLY -> 0xFFFFB34C
            state == null -> 0xFF55E6A4
            state.seconds <= 3 -> 0xFFFF645F
            state.seconds <= 5 -> 0xFFFFB34C
            else -> 0xFFD1DAE5
        }.toInt()
        paint.style = Paint.Style.FILL
        paint.color = if (cue != null) accent else if (state == null) 0xFF0D4235.toInt() else 0xFF202730.toInt()
        canvas.drawCircle(r, r, r, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = r * .12f
        paint.color = 0x40FFFFFF
        canvas.drawCircle(r, r, r * .88f, paint)
        paint.color = accent
        val fraction = state?.let { it.seconds.toFloat() / it.total } ?: 1f
        val pad = r * .12f
        canvas.drawArc(pad, pad, 2 * r - pad, 2 * r - pad, -90f, 360 * fraction, false, paint)
        paint.style = Paint.Style.FILL
        paint.color = if (cue != null) Color.BLACK else Color.WHITE
        paint.textSize = r * (if (label.length == 3) .76f else .94f)
        if (pulse) {
            paint.textSize *= 1f + .06f * cos(drawingTime * .01).toFloat()
            postInvalidateOnAnimation()
        }
        canvas.drawText(label, r, r - (paint.ascent() + paint.descent()) / 2f, paint)
    }
}
