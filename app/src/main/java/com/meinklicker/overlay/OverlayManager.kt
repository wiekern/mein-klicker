package com.meinklicker.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import android.os.Build
import android.util.Size
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import com.meinklicker.util.ScreenInfo
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * 统一管理无障碍服务托管的悬浮窗。所有窗口都用 TOP|START + LAYOUT_NO_LIMITS + SHORT_EDGES，
 * 因此 params.x/y 就是屏幕绝对像素，与手势坐标一致。
 */
class OverlayManager(private val context: Context) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val views = mutableSetOf<View>()
    private val density = context.resources.displayMetrics.density

    @Suppress("DEPRECATION")
    val displayId: Int get() = wm.defaultDisplay.displayId

    val screen: Size get() = ScreenInfo.realSize(context)

    fun dp(value: Int): Int = (value * density).roundToInt()

    internal fun windowInsets(view: View): WindowInsets? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) wm.maximumWindowMetrics.windowInsets
        else view.rootWindowInsets

    internal fun safeArea(view: View): Rect {
        val size = screen
        val insets = windowInsets(view)
        val safe = when {
            insets == null -> Insets.NONE
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Insets.toCompatInsets(insets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            ))
            else -> WindowInsetsCompat.toWindowInsetsCompat(insets, view).getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
        }
        val margin = dp(4)
        return Rect(safe.left + margin, safe.top + margin,
            size.width - safe.right - margin, size.height - safe.bottom - margin)
    }

    fun newParams(
        x: Int = 0,
        y: Int = 0,
        width: Int = LayoutParams.WRAP_CONTENT,
        height: Int = LayoutParams.WRAP_CONTENT,
        focusable: Boolean = false,
    ) = LayoutParams(
        width,
        height,
        LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        (if (focusable) 0 else LayoutParams.FLAG_NOT_FOCUSABLE) or
            LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        this.x = x
        this.y = y
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    fun isShown(view: View) = view in views

    fun add(view: View, params: LayoutParams) {
        if (views.add(view)) wm.addView(view, params)
    }

    fun update(view: View, params: LayoutParams) {
        if (view in views) wm.updateViewLayout(view, params)
    }

    fun setTouchable(view: View, params: LayoutParams, touchable: Boolean) {
        params.flags = if (touchable) {
            params.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            params.flags or LayoutParams.FLAG_NOT_TOUCHABLE
        }
        update(view, params)
    }

    /** 等窗口的触摸区域变更传到输入系统，再向下层应用补发手势。 */
    suspend fun awaitTouchReleased() {
        repeat(2) {
            suspendCancellableCoroutine { cont ->
                val callback = Choreographer.FrameCallback { if (cont.isActive) cont.resume(Unit) }
                Choreographer.getInstance().postFrameCallback(callback)
                cont.invokeOnCancellation { Choreographer.getInstance().removeFrameCallback(callback) }
            }
        }
        delay(16)
    }

    fun remove(view: View) {
        if (views.remove(view)) wm.removeViewImmediate(view)
    }

    fun removeAll() {
        views.toList().forEach(::remove)
    }
}
