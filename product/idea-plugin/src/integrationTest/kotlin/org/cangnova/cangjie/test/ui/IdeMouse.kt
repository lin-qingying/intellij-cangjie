package org.cangnova.cangjie.test.ui

import com.intellij.driver.model.RemoteMouseButton
import java.awt.Point
import java.awt.event.InputEvent

/** 通过被测 IDEA 的 Driver Robot 发送真实桌面鼠标输入。 */
class IdeMouse internal constructor(private val session: IdeTestSession) {
    private val robot get() = session.ui.robot.robot
    fun moveTo(point: Point) = robot.moveMouse(point)
    fun currentPosition(): Point = java.awt.MouseInfo.getPointerInfo().location
    fun wait(milliseconds: Int) {
        require(milliseconds >= 0)
        Thread.sleep(milliseconds.toLong())
        waitForIdle()
    }
    fun waitForIdle() = robot.waitForIdle()
    fun hover(point: Point) = hover(Point(point.x - 4, point.y), point)
    fun hover(departure: Point, target: Point) {
        require(departure != target)
        moveTo(departure)
        wait(50)
        moveTo(target)
        waitForIdle()
    }
    fun click(point: Point, button: Int = InputEvent.BUTTON1_DOWN_MASK) {
        robot.click(point, mouseButton(button))
        waitForIdle()
    }
    fun doubleClick(point: Point, button: Int = InputEvent.BUTTON1_DOWN_MASK) {
        robot.click(point, mouseButton(button), 2)
        waitForIdle()
    }
    fun scroll(amount: Int) { robot.rotateMouseWheel(amount); waitForIdle() }
    private fun mouseButton(mask: Int): RemoteMouseButton = when (mask) {
        InputEvent.BUTTON1_DOWN_MASK -> RemoteMouseButton.LEFT
        InputEvent.BUTTON2_DOWN_MASK -> RemoteMouseButton.MIDDLE
        InputEvent.BUTTON3_DOWN_MASK -> RemoteMouseButton.RIGHT
        else -> error("Unsupported mouse button mask: $mask")
    }
}
