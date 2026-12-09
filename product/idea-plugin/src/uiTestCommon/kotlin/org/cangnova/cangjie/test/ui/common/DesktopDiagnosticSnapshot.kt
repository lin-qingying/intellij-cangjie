package org.cangnova.cangjie.test.ui.common

import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Robot
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.lang.management.ManagementFactory
import java.security.MessageDigest
import java.time.Instant
import java.util.IdentityHashMap
import java.util.Properties
import java.util.UUID
import javax.imageio.ImageIO

/** 单次诊断采样；PID、线程和图像均来自调用所在 JVM，异常保留原对象及完整 cause/suppressed。 */
class DesktopDiagnosticSnapshot(val source: String) {
    val id: String = UUID.randomUUID().toString()
    val values: Properties = Properties()
    private val firstFailures = linkedMapOf<String, Throwable>()
    private val lastFailures = linkedMapOf<String, Throwable>()
    private val failureCounts = linkedMapOf<String, Long>()

    init {
        put("diagnostic.id", id)
        put("source", source)
        put("sample.utc", Instant.now())
        put("sample.nanoTime", System.nanoTime())
    }

    fun put(key: String, value: Any) {
        values.setProperty(key, value.toString())
    }

    fun observe(key: String, action: () -> Any) {
        try {
            put(key, action())
        } catch (failure: Throwable) {
            recordFailure(key, failure)
        }
    }

    /** 每个有界操作保留首次和最后一次原 Throwable，重复次数单独记录，不制造替代异常。 */
    fun recordFailure(operation: String, failure: Throwable) {
        firstFailures.putIfAbsent(operation, failure)
        lastFailures[operation] = failure
        failureCounts[operation] = (failureCounts[operation] ?: 0L) + 1L
        put("error.$operation.count", failureCounts.getValue(operation))
        put("error.$operation.first", fullTrace(firstFailures.getValue(operation)))
        put("error.$operation.last", fullTrace(failure))
    }

    fun encode(): String {
        put("diagnostic.status", if (firstFailures.isEmpty()) "sampled" else "partial")
        put("diagnostic.failureOperations", firstFailures.size)
        return StringWriter().also { values.store(it, "UI test diagnostic sample") }.toString()
    }

    /** 诊断通道单独重抛原异常；调用方只将它附到测试原失败，不参与 focus/ready 的求值。 */
    fun rethrowFailures() {
        val seen = IdentityHashMap<Throwable, Boolean>()
        val originals = (firstFailures.values + lastFailures.values).filter { seen.put(it, true) == null }
        val first = originals.firstOrNull() ?: return
        originals.drop(1).forEach { failure ->
            if (failure !== first && first.suppressed.none { it === failure }) first.addSuppressed(failure)
        }
        throw first
    }

    fun captureProcess() {
        val process = ProcessHandle.current()
        put("process.pid", process.pid())
        put("process.parent.present", process.parent().isPresent)
        process.parent().ifPresent { put("process.parent.pid", it.pid()) }
        observe("process.startUtc") { process.info().startInstant().orElseThrow() }
        observe("process.executable") { process.info().command().orElseThrow() }
        put("thread.javaId", Thread.currentThread().id)
        put("thread.name", Thread.currentThread().name)
        put("jvm.startMillis", ManagementFactory.getRuntimeMXBean().startTime)
        put("jvm.uptimeMillis", ManagementFactory.getRuntimeMXBean().uptime)
        listOf("java.version", "java.vendor", "java.home", "os.name").forEach { key ->
            observe(key) { checkNotNull(System.getProperty(key)) { "Missing JVM property: $key" } }
        }
        observe("graphics.headless") { GraphicsEnvironment.isHeadless() }
    }

    /** 沿用现有所有屏幕合并协议；额外记录实际参与此次采屏的设备、bounds、transform 与字节摘要。 */
    fun captureScreen(): ByteArray {
        put("capture.beforeUtc", Instant.now())
        put("capture.thread.javaId", Thread.currentThread().id)
        val screens = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
        check(screens.isNotEmpty()) { "No desktop screens are available for screenshot capture" }
        put("capture.screens", screens.size)
        val screenBounds = screens.mapIndexed { index, screen ->
            val configuration = screen.defaultConfiguration
            put("capture.screen.$index.id", screen.getIDstring())
            put("capture.screen.$index.bounds", configuration.bounds)
            put("capture.screen.$index.transform", configuration.defaultTransform)
            put("capture.screen.$index.normalizingTransform", configuration.normalizingTransform)
            configuration.bounds
        }
        val desktopBounds = screenBounds.drop(1).fold(Rectangle(screenBounds.first())) { bounds, next ->
            bounds.union(next)
        }
        put("capture.desktopBounds", desktopBounds)
        val image = BufferedImage(desktopBounds.width, desktopBounds.height, BufferedImage.TYPE_INT_ARGB)
        val graphics = image.createGraphics()
        try {
            screens.zip(screenBounds).forEach { (screen, bounds) ->
                val screenImage = Robot(screen).createScreenCapture(bounds)
                graphics.drawImage(screenImage, bounds.x - desktopBounds.x, bounds.y - desktopBounds.y, null)
            }
        } finally {
            graphics.dispose()
        }
        val output = ByteArrayOutputStream()
        check(ImageIO.write(image, "png", output)) { "No PNG image writer is available" }
        return output.toByteArray().also { bytes ->
            put("capture.bytes", bytes.size)
            put("capture.sha256", sha256(bytes))
            put("capture.afterUtc", Instant.now())
        }
    }

    companion object {
        fun fullTrace(failure: Throwable): String =
            StringWriter().also { failure.printStackTrace(PrintWriter(it)) }.toString()

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
