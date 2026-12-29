package org.cangnova.cangjie.debugger.protobuf.process

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.openapi.application.ApplicationManager
import java.util.concurrent.Callable
import com.intellij.util.system.OS
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 对真实子进程发送 POSIX 信号；Windows 验证原有的不支持合同，不把 Unix 信号退化成通用销毁。 */
class LocalHostSignalTest : BasePlatformTestCase() {
    fun testStopAndContinuePreserveLiveChildProcess() {
        if (LocalHost.os == OS.Windows) {
            for (signal in listOf("SIGSTOP", "SIGCONT")) {
                assertFailsWith<IllegalArgumentException> { LocalHost.sendSignal(1, signal) }
            }
            return
        }
        val process = java.lang.ProcessBuilder("/bin/sleep", "60").start()
        try {
            val pid = Math.toIntExact(process.pid())
            assertEquals(0, sendSignal(pid, "SIGSTOP"))
            PlatformTestUtil.waitWithEventsDispatching("真实子进程进入暂停状态", { processState(pid).startsWith("T") }, 5)
            assertTrue(process.isAlive, "SIGSTOP 必须暂停并保留子进程")
            assertEquals(0, sendSignal(pid, "SIGCONT"))
            PlatformTestUtil.waitWithEventsDispatching("真实子进程恢复运行", { !processState(pid).startsWith("T") }, 5)
            assertTrue(process.isAlive, "SIGCONT 必须恢复原子进程")
        } finally {
            if (process.isAlive) {
                process.destroyForcibly()
                assertTrue(process.waitFor(10, TimeUnit.SECONDS))
            }
        }
    }

    private fun processState(pid: Int): String {
        val command = java.lang.ProcessBuilder("/bin/ps", "-o", "state=", "-p", pid.toString()).start()
        val output = command.inputStream.bufferedReader().use { it.readText() }
        assertTrue(command.waitFor(10, TimeUnit.SECONDS))
        assertEquals(0, command.exitValue())
        return output.trim().also { assertTrue(it.isNotEmpty(), "ps 必须返回实际子进程状态") }
    }

    fun testLocalHostRetainsNativeSignalContract() {
        if (LocalHost.os == OS.Windows) {
            assertFailsWith<IllegalArgumentException> { LocalHost.sendSignal(1, "SIGTERM") }
            return
        }
        assertFailsWith<IllegalArgumentException> { LocalHost.sendSignal(0, "SIGTERM") }
        for (name in listOf("SIGTERM", "SIGINT")) {
            val process = java.lang.ProcessBuilder("/bin/sleep", "60").start()
            try {
                val pid = Math.toIntExact(process.pid())
                assertEquals(-1, sendSignal(pid, "CANGJIE_INVALID_SIGNAL"))
                assertTrue(process.isAlive)
                assertEquals(0, sendSignal(pid, name))
                assertTrue(process.waitFor(10, TimeUnit.SECONDS), "信号必须结束实际子进程：$name")
            } finally {
                if (process.isAlive) {
                    process.destroyForcibly()
                    assertTrue(process.waitFor(10, TimeUnit.SECONDS))
                }
            }
        }
    }

    /** CapturingProcessHandler 要求后台执行；等待时派发 EDT，保留实际进程返回值与信号断言。 */
    private fun sendSignal(pid: Int, name: String): Int {
        val future = ApplicationManager.getApplication().executeOnPooledThread(Callable { LocalHost.sendSignal(pid, name) })
        return PlatformTestUtil.waitForFuture(future, TimeUnit.SECONDS.toMillis(10))
    }
}
