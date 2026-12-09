package org.cangnova.cangjie.test.ui

import com.intellij.driver.sdk.ui.components.common.JEditorUiComponent
import com.intellij.driver.sdk.ui.components.common.ideFrame

/** 平台窗口激活策略。底层系统输入与窗口实现由 Driver 管理。 */
internal interface PlatformFocusAdapter {
    fun activateWindow(session: IdeTestSession)
    fun activate(session: IdeTestSession, editor: JEditorUiComponent)
}

/** 使用同一 Driver 的主窗口和编辑器组件获取焦点。 */
internal object DriverPlatformFocusAdapter : PlatformFocusAdapter {
    override fun activateWindow(session: IdeTestSession) {
        val frame = session.ui.robot.ideFrame()
        if (frame.isMinimized()) frame.unminimize()
        frame.toFront()
        session.keyboard.waitForIdle()
        session.waits.until("IDE frame receives focus", java.time.Duration.ofSeconds(5)) { frame.isFocused() }
    }
    override fun activate(session: IdeTestSession, editor: JEditorUiComponent) {
        activateWindow(session)
        editor.click()
        session.keyboard.waitForIdle()
    }
}
