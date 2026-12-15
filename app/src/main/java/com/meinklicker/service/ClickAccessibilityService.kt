package com.meinklicker.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.WindowManager
import com.meinklicker.TAG
import com.meinklicker.container
import com.meinklicker.data.Scheme
import com.meinklicker.data.PanelCheck
import com.meinklicker.data.rotationError
import com.meinklicker.data.detectionSteps
import com.meinklicker.engine.GestureDispatcher
import com.meinklicker.engine.CooldownTimer
import com.meinklicker.overlay.CooldownOverlay
import com.meinklicker.engine.RunState
import com.meinklicker.engine.RunAborted
import com.meinklicker.engine.PanelMatcher
import com.meinklicker.engine.PanelVisibilityGate
import com.meinklicker.overlay.ControlBarOverlay
import com.meinklicker.overlay.MarkerEditorOverlay
import com.meinklicker.overlay.MessageOverlay
import com.meinklicker.overlay.OverlayManager
import com.meinklicker.overlay.RotationPointOverlay
import com.meinklicker.overlay.TapEffectOverlay
import com.meinklicker.overlay.TriggerZoneOverlay
import com.meinklicker.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/** 核心宿主：托管所有悬浮窗，执行手势，把用户动作转给 RunController。 */
class ClickAccessibilityService : AccessibilityService(), ControlBarOverlay.Actions {

    val gestures: GestureDispatcher by lazy {
        AccessibilityGestureDispatcher(this,
            onTap = { x, y -> if (::tapEffect.isInitialized) tapEffect.tapAt(x, y) },
            displayId = { overlays.displayId },
        )
    }

    private val panelScreenshot by lazy { if (Build.VERSION.SDK_INT >= 30) PanelScreenshot(this) else null }

    private var scope: CoroutineScope? = null
    private lateinit var overlays: OverlayManager
    private lateinit var controlBar: ControlBarOverlay
    private lateinit var cooldown: CooldownOverlay
    private val cooldownTimer by lazy {
        CooldownTimer(container.scope, SystemClock::elapsedRealtime) { container.cooldownFeedback.play(it) }
    }
    private var pendingCooldownLayout = false
    private var cooldownSchemeId: String? = null
    private var editor: MarkerEditorOverlay? = null
    private lateinit var rotationPoints: RotationPointOverlay
    private var rotationSelection: Deferred<Boolean>? = null
    private lateinit var triggerZone: TriggerZoneOverlay
    private lateinit var messages: MessageOverlay
    private lateinit var tapEffect: TapEffectOverlay

    /** 补发的点击被触发区自己接住了（FLAG_NOT_TOUCHABLE 尚未生效），需要重发。 */
    private var replayIntercepted = false

    private val runController get() = container.runController
    private val repository get() = container.repository

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.i(TAG, "accessibility service connected")
        initializeOverlays()
    }

    private fun initializeOverlays() {
        // 部分 ROM 会对同一实例重复回调，先清掉上一次的悬浮窗和协程
        teardown(rebuilding = true)
        // 多屏设备上，标记、截图和手势必须使用同一个 display。
        val activeDisplay = if (Build.VERSION.SDK_INT >= 30) rootInActiveWindow?.window?.displayId else null
        val display = activeDisplay?.let { getSystemService(DisplayManager::class.java).getDisplay(it) }
        val overlayContext = if (display != null && Build.VERSION.SDK_INT >= 30) {
            createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null)
        } else this
        overlays = OverlayManager(overlayContext)
        controlBar = ControlBarOverlay(this, overlays, this)
        cooldown = CooldownOverlay(this, overlays, container.cooldown, cooldownTimer) {
            pendingCooldownLayout = true
        }
        triggerZone = TriggerZoneOverlay(this, overlays, ::onTriggerTapped) {
            Log.w(TAG, "replay intercepted")
            appendLatencyLog("${System.currentTimeMillis()} INTERCEPTED by trigger zone")
            replayIntercepted = true
        }
        rotationPoints = RotationPointOverlay(this, overlays, ::onRotationPointTapped)
        messages = MessageOverlay(this, overlays)
        tapEffect = TapEffectOverlay(this, overlays)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope = it }
        container.attachService(this)

        scope.launch {
            container.cooldown.settings.collect { settings ->
                if (!settings.enabled) cooldownTimer.cancel()
                refreshCooldown()
            }
        }
        scope.launch {
            combine(container.cooldown.settings, cooldownTimer.tick, container.cooldownFeedback.highlight, ::Triple)
                .collect { (settings, tick, cue) -> cooldown.dial.render(settings, tick, cue) }
        }

        scope.launch {
            combine(container.controlBarEnabled, container.mainUiVisible) { _, _ -> }
                .collect { refreshControlBarVisibility() }
        }
        scope.launch {
            combine(runController.state, repository.schemes, container.selectedSchemeId, ::Triple)
                .collect { (state, schemes, selectedId) ->
                    when (state) {
                        is RunState.Armed -> {
                            val scheme = schemes.find { it.id == state.schemeId }
                            if (scheme == null || scheme.triggers.isEmpty() || !placeArmBar(scheme)) {
                                runController.disarm()
                                return@collect
                            }
                            triggerZone.show(scheme.triggers)
                        }
                        is RunState.Running -> if (state.fromTrigger) triggerZone.suspendTouch() else triggerZone.hide()
                        RunState.Idle -> {
                            triggerZone.hide()
                            controlBar.restoreAfterArm()
                        }
                    }
                    controlBar.render(state, schemes.find { it.id == selectedId }, schemes)
                    refreshRotationPoints()
                    refreshCooldown()
                }
        }
        // 点击特效只在运行期间显示（全屏、不可触摸）
        scope.launch {
            combine(runController.state, container.tapEffectEnabled) { state, enabled ->
                enabled && state is RunState.Running
            }.collect { if (it) tapEffect.show() else tapEffect.hide() }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        editor?.onDisplayConfigurationChanged()
        if (::rotationPoints.isInitialized) onBarBoundsChanged()
    }

    /** 运行中的每一次点击（含触发补发）都先检测，不让后台监测与点击并行。 */
    suspend fun tapForRun(x: Int, y: Int, durationMs: Long): Boolean {
        val state = runController.state.value as? RunState.Running ?: return false
        awaitCooldownLayout()
        state.panelCheck?.takeIf { it.enabled }?.let { check ->
            if (!detectPanel(check)) throw RunAborted("检测区域已消失，已停止并退出待命")
        }
        currentCoroutineContext().ensureActive()
        return gestures.tap(x, y, durationMs)
    }

    /** 分支和点击前守卫共用截图校验，只有确认画面不匹配才返回 false。 */
    suspend fun detectPanel(reference: PanelCheck): Boolean = try {
        awaitCooldownLayout()
        check(reference.colors.size == PanelMatcher.SAMPLE_COUNT) { "参考采样无效，请重新框选检测区域" }
        PanelVisibilityGate {
            val screen = overlays.screen
            check(screen.width == reference.screenWidth && screen.height == reference.screenHeight) {
                "屏幕尺寸已改变（${screen.width}×${screen.height}，参考 ${reference.screenWidth}×${reference.screenHeight}），请重新框选检测区域"
            }
            controlBar.bounds()?.let { bar ->
                check(!Rect.intersects(bar, Rect(reference.left, reference.top, reference.right, reference.bottom))) {
                    "悬浮栏挡住检测区域，请拖开后重新开始"
                }
            }
            capturePanelFrame().use { frame ->
                check(frame.packageName == reference.packageName) { "当前应用已切换" }
                frame.matches(reference)
            }
        }.isVisible()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw RunAborted("检测失败，已停止：${e.message ?: "无法读取画面"}")
    }

    private suspend fun capturePanelFrame(): PanelScreenshot.Frame {
        check(Build.VERSION.SDK_INT >= 30) { "面板检测需要 Android 11 或以上" }
        return try {
            panelScreenshot!!.capture(overlays.displayId)
        } catch (_: TimeoutCancellationException) {
            throw IllegalStateException("截图超时")
        }
    }

    private suspend fun capturePanel(region: Rect): PanelCheck {
        return capturePanelFrame().use { frame ->
            val colors = frame.sample(region)
            check(PanelMatcher.hasDetail(colors)) { "选区缺少特征，请框选标题文字或图标" }
            val screen = overlays.screen
            PanelCheck(region.left, region.top, region.right, region.bottom,
                screen.width, screen.height, frame.packageName, colors)
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        Log.i(TAG, "accessibility service destroyed")
        teardown()
        super.onDestroy()
    }

    private fun teardown(rebuilding: Boolean = false) {
        val scope = scope ?: return
        this.scope = null
        cooldown.hide()
        if (!rebuilding) cooldownTimer.cancel()
        container.detachService(this)
        editor?.dismiss()
        editor = null
        rotationPoints.hide()
        rotationSelection = null
        overlays.removeAll()
        scope.cancel()
    }

    // ---- 悬浮栏动作 ----

    override fun onRun() {
        val scheme = checkedSelectedScheme() ?: return
        controlBar.bounds()?.let { bar ->
            val hit = scheme.steps.indexOfFirst { bar.contains(it.x, it.y) }
            if (hit >= 0) {
                toast("第 ${hit + 1} 步落在悬浮栏上，请先把悬浮栏拖开")
                return
            }
        }
        Log.i(TAG, "run ${scheme.name}: ${runController.run(scheme.id)}")
    }

    override fun onArm() {
        if (runController.state.value != RunState.Idle) return
        val scheme = checkedSelectedScheme() ?: return
        if (scheme.triggers.isEmpty()) {
            toast("该方案没有触发点，请先在编辑中添加")
            return
        }
        if (!placeArmBar(scheme)) return
        if (runController.arm(scheme.id)) {
            toast(if (scheme.rotationGroup != null) "已待命 · 点 G 选下次执行，点红圈触发"
                else "已待命：点红圈里的目标开始，再点 👆 退出")
        } else {
            controlBar.restoreAfterArm()
        }
    }

    override fun onDisarm() {
        runController.disarm()
        toast("已退出待命")
    }

    override fun onBarBoundsChanged() {
        val schemeId = when (val state = runController.state.value) {
            is RunState.Armed -> state.schemeId
            is RunState.Running -> state.schemeId.takeIf { state.fromTrigger }
            RunState.Idle -> null
        }
        val scheme = schemeId?.let(repository::get)
        if (scheme != null && !placeArmBar(scheme)) runController.disarm()
        refreshRotationPoints()
        refreshCooldown()
    }

    private fun refreshCooldown() {
        if (scope == null) return
        if (!container.cooldown.settings.value.enabled || container.mainUiVisible.value || editor != null) {
            cooldown.hide()
            return
        }
        val state = runController.state.value
        val id = when (state) {
            RunState.Idle -> null
            is RunState.Armed -> state.schemeId
            is RunState.Running -> state.schemeId
        }
        cooldownSchemeId = id
        cooldown.layout(buildList {
            controlBar.bounds()?.let(::add)
            addAll(rotationPoints.bounds())
            id?.let(repository::get)?.let { addAll(schemeObstacles(it)) }
        })
    }

    // 运行状态可能先于浮窗订阅者切换。首个点击或截图需等输入系统应用避让布局。
    private suspend fun awaitCooldownLayout() {
        if (!container.cooldown.settings.value.enabled) return
        val state = runController.state.value as? RunState.Running ?: return
        if (cooldownSchemeId != state.schemeId) refreshCooldown()
        while (pendingCooldownLayout) {
            pendingCooldownLayout = false
            overlays.awaitTouchReleased()
        }
    }

    private fun schemeObstacles(scheme: Scheme): List<Rect> = buildList {
        scheme.triggers.forEach { trigger ->
            val radius = overlays.dp(trigger.radiusDp)
            add(Rect(trigger.x - radius, trigger.y - radius, trigger.x + radius, trigger.y + radius))
        }
        scheme.steps.forEach { add(Rect(it.x, it.y, it.x + 1, it.y + 1)) }
        val detections = scheme.detectionSteps()
        val references = if (detections.isEmpty()) listOfNotNull(scheme.panelCheck?.takeIf { it.enabled })
            else detections.mapNotNull { it.reference }
        references.map { Rect(it.left, it.top, it.right, it.bottom) }.filterNot { it.isEmpty }.let(::addAll)
    }

    private fun placeArmBar(scheme: Scheme): Boolean {
        if (!controlBar.isShown) return true
        if (controlBar.avoidArmObstacles(schemeObstacles(scheme))) return true
        toast("屏幕边缘没有可用位置，请调整触发区或检测范围")
        return false
    }

    private fun refreshRotationPoints() {
        val armed = runController.state.value as? RunState.Armed
        val scheme = armed?.schemeId?.let(repository::get)
        if (scope != null && controlBar.isShown && scheme?.rotationGroup != null &&
            scheme.id == container.selectedSchemeId.value && scheme.rotationError() == null) {
            rotationPoints.show(scheme, controlBar.bounds())
        } else rotationPoints.hide()
    }

    private fun onRotationPointTapped(scheme: Scheme, stepId: String) {
        val armed = runController.state.value as? RunState.Armed ?: return
        if (armed.schemeId != scheme.id || !controlBar.isShown || container.selectedSchemeId.value != scheme.id) return
        val previous = rotationSelection
        // 用户可以连续选点。红圈点击等待这些写入完成后再读取方案。
        rotationSelection = container.scope.async(start = CoroutineStart.UNDISPATCHED) {
            previous?.join()
            if (runController.state.value !== armed) return@async false
            try {
                runController.editSettings { repository.calibrateRotation(scheme, stepId) }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (runController.state.value === armed) {
                    toast(if (e is IllegalStateException) e.message ?: "校准失败" else "校准保存失败，请重试")
                }
                false
            }
        }
    }

    override fun onStop() = runController.stop()

    /** 两种启动方式共用方案检查；分辨率不一致只提示。 */
    private fun checkedSelectedScheme(): Scheme? {
        ensureCurrentDisplay()
        val scheme = container.selectedSchemeId.value?.let(repository::get)
        if (scheme == null || scheme.steps.isEmpty()) {
            toast("请先选择一个有步骤的方案")
            return null
        }
        val screen = overlays.screen
        if (scheme.screenWidth != screen.width || scheme.screenHeight != screen.height) {
            toast("方案分辨率 ${scheme.screenWidth}×${scheme.screenHeight} 与当前屏幕不一致，位置可能偏移")
        }
        return scheme
    }

    /**
     * 拦截 → 补发：先让触发区不再拦截触摸，等几帧，再在按下的位置补发点击。
     * 偶尔 flag 仍未在输入系统生效，补发会被触发区接住；这时再等一轮后重发。
     */
    private fun onTriggerTapped(index: Int, x: Int, y: Int) {
        val armed = runController.state.value as? RunState.Armed ?: return
        val pending = rotationSelection
        if (pending?.isActive == true) {
            scope?.launch {
                if (pending.await() && runController.state.value === armed) onTriggerTapped(index, x, y)
            }
            return
        }
        val upAt = SystemClock.uptimeMillis()
        rotationPoints.hide()
        triggerZone.suspendTouch()
        replayIntercepted = false
        val started = runController.onTriggerTapped(
            index, x, y,
            beforeReplay = { triggerZone.awaitTouchReleased() },
            retryIf = {
                if (replayIntercepted) {
                    replayIntercepted = false
                    appendLatencyLog("${System.currentTimeMillis()} retry replay")
                    triggerZone.awaitTouchReleased()
                    true
                } else {
                    false
                }
            },
            onReplayed = { recordReplayLatency(x, y, SystemClock.uptimeMillis() - upAt) },
        )
        // 没开始运行但仍在待命（触发点刚被改动）：状态不变不会刷新触发区，这里恢复成可触摸
        val state = runController.state.value
        if (!started && state is RunState.Armed) {
            repository.get(state.schemeId)?.triggers?.takeIf { it.isNotEmpty() }?.let(triggerZone::show)
            refreshRotationPoints()
        }
    }

    override fun onOpenMain() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun onEdit() {
        startEditor(container.selectedSchemeId.value?.let(repository::get))
    }

    override fun onNewScheme() = startEditor(null)

    override fun onSelectScheme(id: String) = container.selectScheme(id)

    /** 编辑期间隐藏悬浮栏，只显示标记和编辑栏。 */
    private fun startEditor(scheme: Scheme?) {
        if (editor != null || runController.state.value != RunState.Idle) return
        ensureCurrentDisplay()
        val defaultName = "方案 ${repository.schemes.value.size + 1}"
        editor = MarkerEditorOverlay(this, overlays, scheme, defaultName, ::toast, gestures::tap,
            onCapturePanel = ::capturePanel,
        ) { result ->
            editor = null
            if (result != null) {
                // 用进程级作用域：服务恰好断开时也要把文件和内存都更新完
                container.scope.launch {
                    repository.save(result)
                    container.selectScheme(result.id)
                    toast("已保存「${result.name}」")
                }
            }
            refreshControlBarVisibility()
        }.also { it.show() }
        refreshControlBarVisibility()
    }

    private fun refreshControlBarVisibility() {
        val visible = container.controlBarEnabled.value && editor == null && !container.mainUiVisible.value
        if (visible) controlBar.show() else controlBar.hide()
        onBarBoundsChanged()
    }

    private fun ensureCurrentDisplay() {
        if (Build.VERSION.SDK_INT >= 30 && editor == null && runController.state.value == RunState.Idle) {
            val displayId = rootInActiveWindow?.window?.displayId ?: return
            if (displayId != overlays.displayId) initializeOverlays()
        }
    }

    private val isDebuggable: Boolean
        get() = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    /**
     * 补发延迟打点。部分 ROM（vivo）会屏蔽应用日志，所以 debug 包同时追加到 files/latency.log
     * （`adb shell run-as com.meinklicker cat files/latency.log`）并在屏幕上提示。
     */
    private fun recordReplayLatency(x: Int, y: Int, ms: Long) {
        val line = "${System.currentTimeMillis()} replay ($x, $y) ${ms}ms"
        Log.i(TAG, line)
        appendLatencyLog(line)
        if (isDebuggable) messages.show("补发延迟 $ms ms", 1200)
    }

    /** 只在 debug 包里写文件，release 包不留诊断文件。 */
    private fun appendLatencyLog(line: String) {
        if (!isDebuggable) return
        runCatching { File(filesDir, "latency.log").appendText(line + "\n") }
    }

    /** vivo 等 ROM 在通知权限关闭时会屏蔽 Toast，所以用悬浮窗提示。 */
    fun showRunError(text: String) = toast(text)

    private fun toast(text: String) {
        Log.i(TAG, "message: $text")
        messages.show(text)
    }
}
