package org.cangnova.cangjie.test.ui

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/** 带超时的 IDE 状态等待器。 */
class IdeWaits internal constructor(
    private val session: IdeTestSession,
    private val defaultTimeout: Duration,
) {
    fun driverConnected(timeout: Duration = defaultTimeout) {
        await("Driver connection", timeout) { session.driver.isConnected }
    }

    /** 启动屏障与 SDK hook 使用同一工程范围，避免在欢迎窗口或其他工程上继续执行。 */
    fun projectOpened(timeout: Duration = defaultTimeout) {
        val expected = session.currentProjectPath
        val description = if (expected == null) "IDE project open" else "IDE project open at $expected"
        await(description, timeout) {
            session.withRemoteContext {
                val opened = service(RemoteProjectManager::class).getOpenProjects().singleOrNull()
                    ?: return@withRemoteContext false
                if (expected == null) return@withRemoteContext true
                val basePath = opened.getBasePath() ?: return@withRemoteContext false
                Files.isSameFile(expected, Path.of(basePath))
            }
        }
    }

    fun until(description: String, timeout: Duration = defaultTimeout, condition: () -> Boolean) =
        await(description, timeout, POLL_INTERVAL, condition)

    /** 适用于内容可能被多个异步文档 target 短暂替换的 UI 状态。 */
    fun untilResponsive(
        description: String,
        timeout: Duration,
        pollInterval: Duration,
        condition: () -> Boolean,
    ) = await(description, timeout, pollInterval, condition)

    private fun await(
        description: String,
        timeout: Duration,
        pollInterval: Duration = POLL_INTERVAL,
        condition: () -> Boolean,
    ) {
        require(!timeout.isNegative && !timeout.isZero) { "timeout must be positive" }
        require(!pollInterval.isNegative && !pollInterval.isZero) { "pollInterval must be positive" }
        val deadline = System.nanoTime() + timeout.toNanos()
        var lastFailure: Throwable? = null
        while (System.nanoTime() < deadline) {
            try {
                if (condition()) return
                lastFailure = null
            } catch (failure: Throwable) {
                lastFailure = failure
            }
            Thread.sleep(pollInterval.toMillis())
        }
        throw AssertionError("Timed out after $timeout waiting for $description", lastFailure)
    }

    private companion object {
        val POLL_INTERVAL: Duration = Duration.ofMillis(250)
    }
}
