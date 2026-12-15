package com.meinklicker.service

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.pm.ActivityInfo
import android.view.InputDevice
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.meinklicker.container
import com.meinklicker.data.*
import com.meinklicker.engine.RunState
import com.meinklicker.ui.MainActivity
import com.meinklicker.util.ScreenInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class CooldownOverlayTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ui = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val app = inst.targetContext.container
    private val store = app.cooldown
    private val component = "${inst.targetContext.packageName}/${ClickAccessibilityService::class.java.name}"
    private val hits = AtomicInteger()

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command))
        .bufferedReader().use { it.readText().trim() }

    private fun await(message: String, condition: () -> Boolean) {
        val limit = SystemClock.elapsedRealtime() + 8000
        while (!condition()) {
            if (SystemClock.elapsedRealtime() >= limit) fail(message)
            SystemClock.sleep(50)
        }
    }

    private fun nodes(text: String) = ui.windows.flatMap {
        it.root?.findAccessibilityNodeInfosByText(text).orEmpty()
    }

    private fun bounds() = Rect().also(nodes("技能冷却，").single()::getBoundsInScreen)

    private fun tap(rect: Rect = bounds()) {
        shell("input tap ${rect.centerX()} ${rect.centerY()}")
    }

    private fun click(label: String) {
        await("找不到 $label") { nodes(label).any { it.text?.toString() == label } }
        val target = nodes(label).first { it.text?.toString() == label }
        assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        inst.waitForIdleSync()
    }

    private fun service(on: Boolean) {
        val current = shell("settings get secure enabled_accessibility_services").split(':')
            .filter { it.isNotBlank() && it != "null" && it != component }
        val services = if (on) current + component else current
        if (services.isEmpty()) shell("settings delete secure enabled_accessibility_services")
        else shell("settings put secure enabled_accessibility_services ${services.joinToString(":")}")
        if (on) shell("settings put secure accessibility_enabled 1")
        await("服务连接状态应为 $on") { (app.serviceFlow.value != null) == on }
    }

    private fun withDial(block: (ActivityScenario<MainActivity>) -> Unit) {
        val previous = store.settings.value
        val bar = app.controlBarEnabled.value
        val system = listOf("enabled_accessibility_services", "accessibility_enabled").associateWith {
            shell("settings get secure $it")
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContentView(FrameLayout(activity).apply {
                        setOnTouchListener { _, event ->
                            if (event.actionMasked == MotionEvent.ACTION_UP) hits.incrementAndGet()
                            true
                        }
                    })
                }
                service(true)
                ui.serviceInfo = ui.serviceInfo.apply {
                    flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                }
                inst.runOnMainSync {
                    app.setControlBarEnabled(false)
                    store.update { CooldownSettings(enabled = true, sound = false, vibrate = false) }
                    app.setMainUiVisible(false)
                }
                await("独立按钮未显示") { nodes("技能冷却，待命 60 秒").size == 1 }
                block(scenario)
            }
        } finally {
            inst.runOnMainSync {
                app.runController.reset()
                store.update { previous }
                app.setControlBarEnabled(bar)
            }
            system.forEach { (key, value) ->
                if (value == "null") shell("settings delete secure $key")
                else shell("settings put secure $key $value")
            }
        }
    }

    @Test fun independentTimerSurvivesHidingButNotDisconnect() = withDial {
        tap()
        await("没有开始计时") { nodes("技能冷却，剩余").size == 1 }
        assertEquals(0, hits.get())
        inst.runOnMainSync { app.setMainUiVisible(true) }
        await("首页应隐藏按钮") { nodes("技能冷却，").isEmpty() }
        SystemClock.sleep(1100)
        inst.runOnMainSync { app.setMainUiVisible(false) }
        await("恢复后倒计时未继续") {
            nodes("技能冷却，剩余").singleOrNull()?.contentDescription?.contains("60 秒") == false
        }
        service(false)
        await("断连未移除窗口") { nodes("技能冷却，").isEmpty() }
        service(true)
        await("重连应回到待命") { nodes("技能冷却，待命 60 秒").size == 1 }
        assertEquals(1, nodes("技能冷却，").size)
        inst.runOnMainSync { store.update { it.copy(seconds = 3, advance = 1) } }
        await("时长未刷新") { nodes("技能冷却，待命 3 秒").isNotEmpty() }
        tap()
        await("预告未触发") { app.cooldownFeedback.highlight.value?.name == "EARLY" }
        await("完成未触发") { app.cooldownFeedback.highlight.value?.name == "READY" }
        await("未自动恢复待命") { nodes("技能冷却，待命 3 秒").size == 1 }
        tap()
        await("不能开始下一轮") { nodes("技能冷却，剩余").isNotEmpty() }
        tap()
        await("再次单击未取消") { nodes("技能冷却，待命 3 秒").size == 1 }
        assertEquals(0, hits.get())
    }

    @Test fun dragLockAndLongPress() = withDial {
        fun swipe(distance: Int, duration: Int) {
            val x = bounds().centerX()
            val y = bounds().centerY()
            shell("input swipe $x $y ${x - distance} $y $duration")
        }
        val initial = bounds()
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                initial.exactCenterX(), initial.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue(ui.injectInputEvent(event, true))
            event.recycle()
        }
        assertEquals(1, nodes("技能冷却，待命 60 秒").size)
        swipe(220, 180)
        await("拖动无效") { bounds().left < initial.left - 150 }
        val saved = bounds()
        swipe(0, 900)
        click("+10")
        click("取消")
        assertEquals(60, store.settings.value.seconds)
        swipe(0, 900)
        click("+5")
        click("锁定按钮位置")
        click("确定")
        await("快捷设置未保存") { store.settings.value.locked && store.settings.value.seconds == 65 }
        swipe(220, 180)
        assertEquals(saved, bounds())
        assertEquals(1, nodes("技能冷却，待命 65 秒").size)
        swipe(0, 900)
        click("锁定按钮位置")
        click("确定")
        await("未解锁") { !store.settings.value.locked }
        assertEquals(0, hits.get())
    }

    @Test fun restoresEachOrientation() = withDial { scenario ->
        fun rotate(wide: Boolean) {
            scenario.onActivity {
                it.requestedOrientation = if (wide) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            await("屏幕未旋转") { ScreenInfo.realSize(inst.targetContext).let { (it.width > it.height) == wide } }
            inst.waitForIdleSync()
            scenario.onActivity { app.setMainUiVisible(false) }
            await("旋转后按钮未显示") { nodes("技能冷却，").size == 1 }
        }
        inst.runOnMainSync {
            store.update { it.copy(portrait = CooldownPosition(230, 420), landscape = CooldownPosition(510, 350)) }
        }
        await("竖屏位置错误") { bounds().left == 230 }
        tap()
        rotate(true)
        await("横屏位置错误") { bounds().left == 510 }
        rotate(false)
        await("竖屏位置没有恢复") { bounds().left == 230 }
        assertEquals(1, nodes("技能冷却，剩余").size)
    }

    @Test fun avoidsStepAndHidesWhenFullyBlocked() = withDial {
        val original = bounds()
        val id = UUID.randomUUID().toString()
        val size = ScreenInfo.realSize(inst.targetContext)
        val x = original.centerX()
        val y = original.centerY()
        val scheme = Scheme(id, "冷却避让", size.width, size.height, steps = listOf(Step(x, y, 0)),
            triggers = listOf(TriggerConfig(x, y)), updatedAt = 0)
        try {
            runBlocking { withContext(Dispatchers.Main) {
                app.repository.save(scheme)
                assertTrue(app.runController.run(id))
            } }
            await("首个点击未到达下层") { hits.get() == 1 }
            await("运行后没有恢复") { app.runController.state.value == RunState.Idle && bounds() == original }
            assertEquals(1, nodes("技能冷却，待命 60 秒").size)
            inst.runOnMainSync { assertTrue(app.runController.arm(id)) }
            await("未避开触发窗") { !bounds().contains(x, y) }
            val panel = PanelCheck(0, 0, size.width, size.height, size.width, size.height, inst.targetContext.packageName, emptyList())
            runBlocking { withContext(Dispatchers.Main) { app.repository.save(scheme.copy(panelCheck = panel)) } }
            await("无空位应隐藏") { nodes("技能冷却，").isEmpty() }
            inst.runOnMainSync { app.runController.disarm() }
            await("退出待命未恢复") { nodes("技能冷却，").size == 1 && bounds() == original }
        } finally {
            runBlocking { withContext(Dispatchers.Main) {
                app.runController.reset()
                app.repository.delete(id)
            } }
        }
    }
}
