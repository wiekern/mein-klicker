package com.meinklicker

import android.content.Context
import android.os.SystemClock
import com.meinklicker.data.CooldownStore
import com.meinklicker.data.SchemeRepository
import com.meinklicker.engine.ClickEngine
import com.meinklicker.engine.CooldownFeedback
import com.meinklicker.service.AndroidCueOutput
import com.meinklicker.engine.GestureDispatcher
import com.meinklicker.engine.RunAborted
import com.meinklicker.engine.RunController
import com.meinklicker.service.ClickAccessibilityService
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** 手写的依赖容器，在 [App] 中创建，进程内单例。 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** 进程级主线程作用域，RunController 的 Job 跑在这里。 */
    val scope = MainScope()

    val repository = SchemeRepository(File(appContext.filesDir, "schemes.json"))
    val cooldown = CooldownStore(prefs.getString("cooldown", null)) {
        prefs.edit().putString("cooldown", it).apply()
    }
    val cooldownFeedback by lazy { CooldownFeedback(scope, cooldown.settings, AndroidCueOutput(appContext)) }

    private val _serviceFlow = MutableStateFlow<ClickAccessibilityService?>(null)
    /** 当前在线的无障碍服务实例，null 表示服务未连接。 */
    val serviceFlow: StateFlow<ClickAccessibilityService?> = _serviceFlow.asStateFlow()

    /** 把点击转给当前在线的服务；服务不在线时视为被取消。 */
    private val gestures = object : GestureDispatcher {
        override suspend fun tap(x: Int, y: Int, durationMs: Long): Boolean =
            _serviceFlow.value?.tapForRun(x, y, durationMs) ?: false
    }

    private val engine = ClickEngine(gestures) { check ->
        val service = _serviceFlow.value ?: throw RunAborted("面板检测不可用，已停止")
        service.detectPanel(check)
    }

    val runController = RunController(engine, scope,
        advanceRotation = repository::advanceRotation,
        onError = { _serviceFlow.value?.showRunError(it) },
        uptimeMillis = SystemClock::uptimeMillis,
    ) { repository.get(it) }

    private val _selectedSchemeId = MutableStateFlow(prefs.getString(KEY_SELECTED, null))
    /** 悬浮栏当前选中的方案。 */
    val selectedSchemeId: StateFlow<String?> = _selectedSchemeId.asStateFlow()

    fun selectScheme(id: String?) {
        _selectedSchemeId.value = id
        prefs.edit().putString(KEY_SELECTED, id).apply()
    }

    private val _controlBarEnabled = MutableStateFlow(prefs.getBoolean(KEY_CONTROL_BAR, true))
    /** 是否显示悬浮栏；服务观察它来显示或隐藏。 */
    val controlBarEnabled: StateFlow<Boolean> = _controlBarEnabled.asStateFlow()

    fun setControlBarEnabled(enabled: Boolean) {
        _controlBarEnabled.value = enabled
        prefs.edit().putBoolean(KEY_CONTROL_BAR, enabled).apply()
    }

    private val _mainUiVisible = MutableStateFlow(false)
    /** 主界面是否在前台；在前台时隐藏悬浮栏，避免挡住主界面的控件。 */
    val mainUiVisible: StateFlow<Boolean> = _mainUiVisible.asStateFlow()

    fun setMainUiVisible(visible: Boolean) {
        _mainUiVisible.value = visible
    }

    private val _tapEffectEnabled = MutableStateFlow(prefs.getBoolean(KEY_TAP_EFFECT, true))
    /** 运行时是否在点击位置显示扩散圆圈。 */
    val tapEffectEnabled: StateFlow<Boolean> = _tapEffectEnabled.asStateFlow()

    fun setTapEffectEnabled(enabled: Boolean) {
        _tapEffectEnabled.value = enabled
        prefs.edit().putBoolean(KEY_TAP_EFFECT, enabled).apply()
    }

    fun attachService(service: ClickAccessibilityService) {
        _serviceFlow.value = service
    }

    fun detachService(service: ClickAccessibilityService) {
        if (_serviceFlow.compareAndSet(service, null)) runController.reset()
    }

    private companion object {
        const val KEY_SELECTED = "selected_scheme"
        const val KEY_CONTROL_BAR = "control_bar"
        const val KEY_TAP_EFFECT = "tap_effect"
    }
}

val Context.container: AppContainer get() = (applicationContext as App).container
