package org.cangnova.cangjie.test.ui

import com.intellij.driver.sdk.ui.ui
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.event.InputEvent
import java.awt.event.KeyEvent

/** 真实桌面键盘 API；文本通过系统剪贴板输入，支持 Unicode 和路径字符。 */
class IdeKeyboard internal constructor(private val session: IdeTestSession) {
    private val robot get() = session.driver.ui.robot
    /** 由当前桌面的 AWT 菜单快捷键协议取得 Ctrl/Cmd，供剪贴板和修饰键交互共用。 */
    val shortcutModifierKeyCode: Int
        get() = when (val mask = Toolkit.getDefaultToolkit().menuShortcutKeyMaskEx) {
            InputEvent.CTRL_DOWN_MASK -> KeyEvent.VK_CONTROL
            InputEvent.META_DOWN_MASK -> KeyEvent.VK_META
            else -> error("Unsupported desktop shortcut modifier mask: $mask")
        }

    fun press(vararg keyCodes: Int) {
        require(keyCodes.isNotEmpty())
        val pressed = mutableListOf<Int>()
        try {
            keyCodes.forEach { key -> robot.pressKey(key); pressed += key }
        } finally {
            pressed.asReversed().forEach(robot::releaseKey)
        }
        waitForIdle()
    }

    /** 按住指定修饰键执行 UI 操作，并在操作结束后确保释放，供 Ctrl/Cmd hover 等交互复用。 */
    fun <T> withKeysDown(vararg keyCodes: Int, action: () -> T): T {
        require(keyCodes.isNotEmpty()) { "At least one key must be held down" }
        val distinctKeyCodes = keyCodes.distinct()
        distinctKeyCodes.forEach(robot::pressKey)
        waitForIdle()
        return try {
            action()
        } finally {
            distinctKeyCodes.asReversed().forEach(robot::releaseKey)
            waitForIdle()
        }
    }

    fun typeText(text: String) {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        val original = clipboard.getContents(null)
        try {
            clipboard.setContents(StringSelection(text), null)
            press(shortcutModifierKeyCode, KeyEvent.VK_V)
        } finally {
            clipboard.setContents(original ?: StringSelection(""), null)
        }
    }

    /** 同步被测 IDEA 的事件队列，而非 worker JVM。 */
    fun waitForIdle() = session.driver.ui.robot.waitForIdle()

    fun readClipboardText(): String =
        Toolkit.getDefaultToolkit().systemClipboard.getData(java.awt.datatransfer.DataFlavor.stringFlavor) as String
}
