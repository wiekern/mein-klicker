package com.meinklicker.overlay

import android.content.Context
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.meinklicker.data.CooldownPosition
import com.meinklicker.data.CooldownStore
import com.meinklicker.engine.CooldownTimer
import kotlin.math.roundToInt

internal class CooldownOverlay(
    private val context: Context,
    private val windows: OverlayManager,
    private val store: CooldownStore,
    private val timer: CooldownTimer,
    private val onRelocated: () -> Unit,
) {
    val dial = CooldownDial(context, ::isTap)
    private val params = windows.newParams()
    private val options get() = store.settings.value
    private var panel: View? = null
    private var safe = Rect()
    private var reserved = emptyList<Rect>()
    private var landscape = false
    private var startX = 0f
    private var startY = 0f
    private var originX = 0
    private var originY = 0
    private var pressed = false
    private var moved = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val hold = Runnable { if (pressed && !moved) dial.performLongClick() }

    init {
        dial.setOnClickListener { if (panel != null) dismissPanel() else timer.toggle(options) }
        dial.setOnLongClickListener {
            pressed = false
            if (panel == null) showPanel() else dismissPanel()
            true
        }
        dial.setOnApplyWindowInsetsListener { _, insets ->
            if (safe != windows.safeArea(dial)) dial.post { if (windows.isShown(dial)) layout(reserved) }
            insets
        }
    }

    private fun dismissPanel() {
        panel?.let { windows.remove(it); onRelocated() }
        panel = null
    }

    private fun showPanel() {
        val view = cooldownPanel(context, windows, store, ::dismissPanel)
        view.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val button = Rect(params.x, params.y, params.x + params.width, params.y + params.height)
        val at = findSpace(safe, button.left, button.bottom + windows.dp(6), view.measuredWidth,
            view.measuredHeight, reserved + button)
            ?: findSpace(safe, button.left, button.top, view.measuredWidth, view.measuredHeight, reserved)
            ?: return
        panel = view
        windows.add(view, windows.newParams(at.x, at.y, view.measuredWidth, view.measuredHeight))
    }

    fun layout(obstacles: List<Rect>) {
        val area = windows.safeArea(dial)
        val size = windows.dp(options.sizeDp)
        val screen = windows.screen
        val wide = screen.width > screen.height
        if (area != safe || obstacles != reserved || landscape != wide || params.width != size) {
            cancelTouch()
            dismissPanel()
        }
        safe = area
        reserved = obstacles
        landscape = wide
        if (pressed && moved) return
        val saved = if (wide) options.landscape else options.portrait
        val at = findSpace(area, saved?.x ?: area.right - size, saved?.y ?: area.centerY() - size / 2,
            size, size, obstacles) ?: return hide()
        if (windows.isShown(dial) && params.x == at.x && params.y == at.y && params.width == size) return
        params.width = size
        params.height = size
        params.x = at.x
        params.y = at.y
        if (windows.isShown(dial)) {
            windows.update(dial, params)
            onRelocated()
        } else windows.add(dial, params)
    }

    fun hide() {
        cancelTouch()
        dismissPanel()
        if (windows.isShown(dial)) {
            windows.remove(dial)
            onRelocated()
        }
    }

    private fun cancelTouch() {
        dial.removeCallbacks(hold)
        pressed = false
    }

    private fun isTap(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.rawX
                startY = event.rawY
                originX = params.x
                originY = params.y
                pressed = true
                moved = false
                dial.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                cancelTouch()
                if (windows.isShown(dial)) layout(reserved)
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (!pressed) return false
                val dx = event.rawX - startX
                val dy = event.rawY - startY
                if (dx * dx + dy * dy > slop * slop) {
                    moved = true
                    dial.removeCallbacks(hold)
                }
                if (moved && !options.locked && panel == null) {
                    val at = findSpace(safe, originX + dx.roundToInt(), originY + dy.roundToInt(),
                        params.width, params.height, reserved)
                    if (at != null) {
                        params.x = at.x
                        params.y = at.y
                        windows.update(dial, params)
                    }
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    cancelTouch()
                    if (!moved) return true
                    if (!options.locked && panel == null) {
                        val at = CooldownPosition(params.x, params.y)
                        store.update { if (landscape) it.copy(landscape = at) else it.copy(portrait = at) }
                    }
                }
            }
        }
        return false
    }
}

/** 优先原位；冲突时只需检查障碍物边界和原坐标，避免逐像素搜索。 */
internal fun findSpace(area: Rect, x: Int, y: Int, w: Int, h: Int, obstacles: List<Rect>): CooldownPosition? {
    if (area.width() < w || area.height() < h) return null
    val left = x.coerceIn(area.left, area.right - w)
    val top = y.coerceIn(area.top, area.bottom - h)
    val candidate = Rect(left, top, left + w, top + h)
    if (obstacles.none { Rect.intersects(it, candidate) }) return CooldownPosition(left, top)
    val xs = mutableSetOf(left)
    val ys = mutableSetOf(top)
    for (r in obstacles) {
        xs.add(r.left - w); xs.add(r.right)
        ys.add(r.top - h); ys.add(r.bottom)
    }
    var best: CooldownPosition? = null
    var distance = Long.MAX_VALUE
    for (cx in xs) for (cy in ys) {
        candidate.offsetTo(cx, cy)
        if (!area.contains(candidate)) continue
        val dx = (cx - left).toLong()
        val dy = (cy - top).toLong()
        val d = dx * dx + dy * dy
        if (d < distance && obstacles.none { Rect.intersects(it, candidate) }) {
            distance = d
            best = CooldownPosition(cx, cy)
        }
    }
    return best
}
