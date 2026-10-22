package org.cangnova.cangjie.test.ui

import com.intellij.driver.client.Remote
import com.intellij.driver.sdk.ui.ui
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Robot
import java.awt.image.BufferedImage
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import javax.imageio.ImageIO

/** 保存真实 IDE 的 UI 层级、IDE 日志和失败堆栈到本次 UI 测试的诊断目录。 */
class IdeTestDiagnostics internal constructor(
    private val session: IdeTestSession,
    private val artifactRoot: Path,
) {
    /** 保存覆盖所有显示器的桌面截图并返回图片路径。 */
    fun screenshot(name: String = "screenshot.png"): Path {
        Files.createDirectories(artifactRoot)
        val output = artifactRoot.resolve(safeFileName(name).let { if (it.endsWith(".png")) it else "$it.png" })
        val screens = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
        check(screens.isNotEmpty()) { "No desktop screens are available for screenshot capture" }
        val screenBounds = screens.map { it.defaultConfiguration.bounds }
        // 合并显示器坐标范围，保留位于主屏左侧或上方的负坐标屏幕。
        val desktopBounds = screenBounds.drop(1).fold(Rectangle(screenBounds.first())) { bounds, next ->
            bounds.union(next)
        }
        val image = BufferedImage(desktopBounds.width, desktopBounds.height, BufferedImage.TYPE_INT_ARGB)
        val graphics = image.createGraphics()
        try {
            screens.zip(screenBounds).forEach { (screen, bounds) ->
                val screenImage = Robot(screen).createScreenCapture(bounds)
                graphics.drawImage(
                    screenImage,
                    bounds.x - desktopBounds.x,
                    bounds.y - desktopBounds.y,
                    null,
                )
            }
        } finally {
            graphics.dispose()
        }
        check(ImageIO.write(image, "png", output.toFile())) { "No PNG image writer is available" }
        return output
    }

    /** 收集当前 IDEA 沙箱中的 idea.log，并返回已复制的日志文件。 */
    fun collectIdeLogs(): List<Path> {
        Files.createDirectories(artifactRoot)
        val logDirectory = Path.of(session.driver.utility(RemotePathManager::class).getLogPath())
        return listOf("idea.log", "threadDumps-freeze").mapNotNull { name ->
            val source = logDirectory.resolve(name)
            if (!Files.isRegularFile(source)) return@mapNotNull null
            val destination = artifactRoot.resolve(name)
            Files.copy(source, destination, REPLACE_EXISTING)
            destination
        }
    }

    /** 保存 Driver 暴露的 Swing 可访问层级，供失败后定位真实控件和文本节点。 */
    fun captureUiHierarchy(name: String = "ui-hierarchy"): Path {
        val output = Files.createDirectories(artifactRoot.resolve(safeFileName(name)))
        session.driver.ui.robotProvider.saveHierarchy(output.toString(), "ui.html")
        return output.resolve("ui.html")
    }

    /** 在测试失败后保存 UI 层级、日志和原始异常信息；单项采集错误不覆盖测试失败。 */
    fun captureFailure(failure: Throwable, testName: String = session.testName): Path {
        Files.createDirectories(artifactRoot)
        val manifest = artifactRoot.resolve("failure.txt")
        val errors = mutableListOf<String>()
        runCatching { screenshot("failure-screenshot.png") }
            .onFailure { errors += "Screenshot collection failed: ${it.message}" }
        runCatching { captureUiHierarchy("failure-ui-hierarchy") }
            .onFailure { errors += "UI hierarchy collection failed: ${it.message}" }
        runCatching { collectIdeLogs() }
            .onFailure { errors += "IDE log collection failed: ${it.message}" }
        val trace = StringWriter().also { failure.printStackTrace(PrintWriter(it)) }.toString()
        Files.writeString(
            manifest,
            buildString {
                appendLine("Test: $testName")
                appendLine("IDE: ${session.ideVersion}")
                appendLine("Failure:")
                appendLine(trace)
                if (errors.isNotEmpty()) {
                    appendLine("Artifact collection issues:")
                    errors.forEach(::appendLine)
                }
            },
        )
        return manifest
    }

    private fun safeFileName(name: String): String =
        name.replace(Regex("[^A-Za-z0-9_.-]"), "-").ifBlank { "screenshot" }
}

@Remote("com.intellij.openapi.application.PathManager")
private interface RemotePathManager {
    fun getLogPath(): String
}
