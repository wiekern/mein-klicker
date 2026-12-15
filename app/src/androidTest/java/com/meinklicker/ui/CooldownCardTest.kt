package com.meinklicker.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.meinklicker.container
import com.meinklicker.data.CooldownSettings
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CooldownCardTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun invalidInputAndPreviewDoNotOverwriteSettings() {
        val app = compose.activity.container
        val saved = app.cooldown.settings.value
        try {
            compose.runOnIdle { app.cooldown.update { CooldownSettings(sound = false, vibrate = false) } }
            if (compose.onAllNodes(hasText("同意并进入")).fetchSemanticsNodes().isNotEmpty()) {
                compose.onNodeWithText("同意并进入").performClick()
            }
            compose.onNodeWithText("倒计时设置").performScrollTo().performClick()
            val field = compose.onNode(hasSetTextAction() and hasText("提前（秒）"))
            field.performTextReplacement("60")
            compose.onNodeWithText("完成").assertIsNotEnabled()
            assertEquals(0, app.cooldown.settings.value.advance)
            field.performTextReplacement("5")
            compose.onNodeWithContentDescription("闪烁提醒").performScrollTo().performClick()
            compose.onNodeWithText("测试提前提醒").performScrollTo().performClick()
            compose.onNodeWithText("测试到时提醒").performScrollTo().performClick()
            compose.runOnIdle {
                assertNull(app.cooldownFeedback.highlight.value)
                assertEquals(CooldownSettings(advance = 5, flash = false, sound = false, vibrate = false), app.cooldown.settings.value)
            }
            compose.onNodeWithText("完成").performClick()
            compose.onNodeWithText("60 秒 · 提前 5 秒").assertExists()
        } finally {
            compose.runOnIdle { app.cooldown.update { saved } }
        }
    }
}
