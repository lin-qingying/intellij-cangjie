package org.cangnova.cangjie.test.ui

import com.intellij.driver.sdk.ui.components.common.ideFrame
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** 窗口恢复后以实际编辑器输入结果验证焦点，可在所有 Driver 支持的平台运行。 */
@IdeUiTest
class IdeNativeFocusIdentityUiTest {
    @Test
    fun restoredFrameReceivesEditorInput(session: IdeTestSession) {
        val fixture = session.project.createCangJieFixture("focus_test")
        fixture.open(installedSdkHome = null)
        session.editor.openFile("src/main.cj")
        val frame = session.ui.robot.ideFrame()
        frame.toFront()
        session.editor.focus()
        session.editor.moveCaretToOffset(session.editor.text().length)
        session.keyboard.typeText("\n// focused input\n")
        assertTrue(session.editor.text().endsWith("// focused input\n"))
        session.editor.assertFocused()
    }
}
