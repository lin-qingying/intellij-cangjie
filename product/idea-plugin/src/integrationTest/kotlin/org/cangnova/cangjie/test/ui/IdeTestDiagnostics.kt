package org.cangnova.cangjie.test.ui

import com.intellij.driver.client.impl.DriverImpl
import com.intellij.driver.sdk.ui.remote.SwingHierarchyService
import org.cangnova.cangjie.test.ui.common.DesktopDiagnosticSnapshot
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.io.StringReader
import java.util.Base64
import java.util.Properties
import java.util.UUID

/** UI 测试专用诊断；采样失败保留原 Throwable，绝不代替原测试失败或改变成功判据。 */
class IdeTestDiagnostics internal constructor(
    private val session: IdeTestSession,
    private val artifactRoot: Path,
) {
    companion object {
        /** 截图必须显式启用；默认仅采集结构化回执、异常、UI 层级和日志。 */
        val screenshotsEnabled: Boolean =
            System.getProperty("cangjie.ui.test.screenshots.enabled", "false").toBooleanStrict()

        /** IDEA 启动前核验实际加载的类；缺少策略时无法保证 Starter 遵守截图开关。 */
        internal fun requireStarterScreenshotPolicy() {
            if (screenshotsEnabled) return
            val expected = Path.of(checkNotNull(System.getProperty("cangjie.ui.test.screenshot.policy.dir")) {
                "Screenshot-disabled IDEA launches require the testIdeUi screenshot policy"
            }).toRealPath()
            val driver = DriverImpl::class.java
            val starter = Class.forName("com.intellij.ide.starter.utils.UtilsKt", false, driver.classLoader)
            for (captureClass in listOf(driver, starter)) {
                val actual = Path.of(captureClass.protectionDomain.codeSource.location.toURI()).toRealPath()
                check(actual == expected) { "Screenshot policy missing for ${captureClass.name}: loaded from $actual" }
            }
        }
    }

    /** 沿用 worker 采屏入口，并保存来源 PID、实际设备和字节摘要。 */
    fun screenshot(name: String = "screenshot.png"): Path {
        check(screenshotsEnabled) { "Desktop screenshot capture is disabled for this UI test run" }
        Files.createDirectories(artifactRoot)
        val fileName = safeFileName(name).let { if (it.endsWith(".png")) it else "$it.png" }
        val output = artifactRoot.resolve(fileName)
        val snapshot = workerSnapshot("worker:screenshot")
        val bytes = snapshot.captureScreen()
        Files.write(output, bytes)
        snapshot.put("capture.output", output)
        diagnostic("worker-screenshot-metadata") {
            snapshot.encode()
            saveProperties("$fileName.properties", snapshot.values)
            snapshot.rethrowFailures()
        }
        return output
    }

    internal fun captureWorkerLaunch() = diagnostic("worker-launch") {
        val launch = checkNotNull(session.diagnosticLaunch) { "No Starter launch identity was captured" }
        val snapshot = workerSnapshot("worker:launch")
        snapshot.put("launch.number", launch.number)
        snapshot.put("diagnostics.screenshots.enabled", screenshotsEnabled)
        snapshot.put("starter.pid", launch.starterPid)
        snapshot.put("expected.config", launch.sandbox.configDirectory)
        snapshot.put("expected.system", launch.sandbox.systemDirectory)
        launch.sandbox.diagnosticLogDirectory?.let { snapshot.put("expected.log", it) }
        snapshot.encode()
        saveProperties("launch-" + launch.number + "-worker.properties", snapshot.values)
        snapshot.rethrowFailures()
    }

    /** 绑定只核验真实 Starter PID 和已有目录；不通过窗口名、标题或版本猜测另一个 IDEA。 */
    internal fun captureLaunchBinding() {
        try {
            captureLaunchBindingStrict()
        } catch (failure: Throwable) {
            recordProblem("launch-binding", failure)
            throw failure
        }
    }

    /** Driver root 绑定是输入授权门禁；诊断保存失败或身份不符必须向调用者传播。 */
    private fun captureLaunchBindingStrict() {
        val launch = checkNotNull(session.diagnosticLaunch) { "No Starter launch identity was captured" }
        val remote = remoteService()
        val properties = decode(remote.captureProcessDesktopDiagnostics())
        val snapshot = workerSnapshot("worker:binding")
        properties.forEach { key, value -> snapshot.put("driver.$key", value) }
        snapshot.put("test.name", session.testName)
        snapshot.put("launch.number", launch.number)
        snapshot.put("starter.pid", launch.starterPid)
        val driverPid = required(properties, "process.pid").toLong()
        check(driverPid > 0) { "Invalid Driver process PID: $driverPid" }
        val expectedLog = checkNotNull(launch.sandbox.diagnosticLogDirectory) { "IDERunContext.logsDir was not captured" }
        val pidMatches = launch.starterPid == driverPid
        val configMatches = Files.isSameFile(launch.sandbox.configDirectory, Path.of(required(properties, "ide.config")))
        val systemMatches = Files.isSameFile(launch.sandbox.systemDirectory, Path.of(required(properties, "ide.system")))
        val logMatches = Files.isSameFile(expectedLog, Path.of(required(properties, "ide.log")))
        val verified = pidMatches && configMatches && systemMatches && logMatches
        snapshot.put("binding.pidMatches", pidMatches)
        snapshot.put("binding.configMatches", configMatches)
        snapshot.put("binding.systemMatches", systemMatches)
        snapshot.put("binding.logMatches", logMatches)
        snapshot.put("binding.status", if (verified) "verified" else "mismatch")
        snapshot.put("expected.config", launch.sandbox.configDirectory)
        snapshot.put("expected.system", launch.sandbox.systemDirectory)
        snapshot.put("expected.log", expectedLog)
        snapshot.encode()
        val file = saveProperties("launch-" + launch.number + "-binding-" + required(properties, "diagnostic.id") + ".properties", snapshot.values)
        println("UI_TEST_PROCESS_BINDING test=" + session.testName + "; starterPid=" + launch.starterPid +
            "; driverPid=" + driverPid + "; binding=" + snapshot.values.getProperty("binding.status") + "; metadata=" + file)
        acceptRemoteFailures(properties, remote, null)
        diagnostic("binding-worker-metadata") { snapshot.rethrowFailures() }
        check(verified) { "Starter/Driver PID or config/system/log binding mismatch; metadata=$file" }
    }

    private fun remoteScreenshot(primaryFailure: Throwable) {
        check(screenshotsEnabled) { "Desktop screenshot capture is disabled for this UI test run" }
        val remote = remoteService()
        val response = remote.captureDesktopScreenshot()
        check(response.size == 2) { "Invalid remote screenshot diagnostic payload" }
        val properties = decode(response[0])
        val bytes = Base64.getDecoder().decode(response[1])
        check(bytes.size.toString() == required(properties, "capture.bytes")) { "Remote screenshot byte count changed in transit" }
        check(DesktopDiagnosticSnapshot.sha256(bytes) == required(properties, "capture.sha256")) { "Remote screenshot digest changed in transit" }
        val output = artifactRoot.resolve("failure-remote-screenshot.png")
        Files.write(output, bytes)
        properties.setProperty("capture.output", output.toString())
        saveProperties("failure-remote-screenshot.png.properties", properties)
        acceptRemoteFailures(properties, remote, primaryFailure)
    }

    private fun remoteDesktop(primaryFailure: Throwable) {
        val remote = remoteService()
        val properties = decode(remote.captureProcessDesktopDiagnostics())
        saveProperties("failure-driver-desktop.properties", properties)
        acceptRemoteFailures(properties, remote, primaryFailure)
    }

    /** 同一requestId只取已封存证据；原SDK准备失败回执在后续旁路doc调用之前先落盘。 */
    internal fun captureProjectReadExit(requestId: String, primaryFailure: Throwable?) =
        diagnostic("project-read-exit", primaryFailure) {
            val launch = session.requireDriverRootBinding()
            val remote = remoteService()
            for (encoded in remote.projectReadDiagnostics(requestId)) {
                val properties = decode(encoded)
                check(required(properties, "request.id") == requestId) { "Project-read RPC identity changed" }
                check(required(properties, "process.pid").toLong() == launch.starterPid) { "Project-read Driver PID changed" }
                check(Files.isSameFile(Path.of(required(properties, "ide.config")), launch.sandbox.configDirectory))
                check(Files.isSameFile(Path.of(required(properties, "ide.system")), launch.sandbox.systemDirectory))
                check(Files.isSameFile(Path.of(required(properties, "ide.log")), checkNotNull(launch.sandbox.diagnosticLogDirectory)))
                val prefix = "project-read-" + required(properties, "diagnostic.id")
                properties.setProperty("client.test.name", session.testName)
                properties.setProperty("client.received.utc", java.time.Instant.now().toString())
                properties.setProperty("client.received.nanoTime", System.nanoTime().toString())
                saveProperties(prefix + ".properties", properties)
                // properties本身也保存完整dump；独立UTF-8文本便于读取真实等待线程。
                for (key in properties.stringPropertyNames().filter { it.startsWith("threadDump.") && it.endsWith(".text") }) {
                    val index = key.removePrefix("threadDump.").removeSuffix(".text").toInt()
                    check(index > 0)
                    Files.writeString(artifactRoot.resolve(prefix + "-thread-dump-" + index + ".txt"), required(properties, key), UTF_8)
                }
                acceptRemoteFailures(properties, remote, primaryFailure)
            }
        }

    /** 只使用已完成正常连接流程的 Driver；启动失败诊断不会再次触发 BackgroundRun 的 lazy connection wait。 */
    private fun remoteService(): RemoteUiTestHookService =
        checkNotNull(session.diagnosticDriver) { "No connected Driver is available for diagnostics" }
            .service(RemoteUiTestHookService::class)

    private fun acceptRemoteFailures(
        properties: Properties,
        remote: RemoteUiTestHookService,
        primaryFailure: Throwable?,
    ) {
        val id = required(properties, "diagnostic.id")
        if (required(properties, "diagnostic.failureOperations").toInt() > 0 && session.consumeDiagnosticFailure(id)) {
            diagnostic("driver-native-" + id, primaryFailure) { remote.rethrowDiagnosticFailure(id) }
        }
    }

    private fun workerSnapshot(source: String): DesktopDiagnosticSnapshot =
        DesktopDiagnosticSnapshot(source).also {
            it.captureProcess()
            // worker source set 不增加 JNA 编译依赖；不把 Java thread id 冒充 native thread/desktop。
            it.put("nativeDesktop.sampled", false)
        }

    /** 绑定本次 Driver 日志根后保存整棵日志树；目录型线程转储不能按普通文件跳过。 */
    fun collectIdeLogs(): List<Path> {
        Files.createDirectories(artifactRoot)
        // 日志位置由本地 Starter 在启动时记录；IDE 崩溃后也不需要远程 RPC。
        val launch = checkNotNull(session.diagnosticLaunch) { "No Starter launch identity was captured" }
        val logDirectory = checkNotNull(launch.sandbox.diagnosticLogDirectory).toRealPath()
        val outputRoot = artifactRoot.toRealPath()
        check(!outputRoot.startsWith(logDirectory)) { "UI artifacts must be outside the Driver log tree" }
        val savedFiles = mutableListOf<Path>()
        val logIndex = Properties()
        // 不跟随链接；遇到越界或不可保存的条目必须报错，由原 captureFailure 保留为 suppressed。
        Files.walk(logDirectory).use { sources ->
            sources.filter { it != logDirectory }.forEach { source ->
                check(!Files.isSymbolicLink(source)) { "A Driver log entry is a symbolic link: " + source }
                check(source.toRealPath().startsWith(logDirectory)) { "A Driver log entry escaped its bound root: " + source }
                val relative = logDirectory.relativize(source)
                if (Files.isDirectory(source, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return@forEach
                // 转储原目录可能包含 SDK 全名；输出采用短编号，并在索引保留原相对路径。
                val destination = if (relative == Path.of("idea.log")) outputRoot.resolve(relative)
                    else outputRoot.resolve("ide-logs").resolve("log-${savedFiles.size}-${safeFileName(source.fileName.toString())}")
                val normalizedDestination = destination.normalize()
                check(normalizedDestination.startsWith(outputRoot) && normalizedDestination != outputRoot) {
                    "A Driver log artifact escaped its invocation directory"
                }
                check(Files.isRegularFile(source, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    "A Driver log entry is not a regular file: " + source
                }
                Files.createDirectories(normalizedDestination.parent)
                Files.copy(source, normalizedDestination, REPLACE_EXISTING)
                logIndex.setProperty(outputRoot.relativize(normalizedDestination).toString(), relative.toString())
                savedFiles.add(normalizedDestination)
            }
        }
        val finalLaunch = checkNotNull(session.diagnosticLaunch)
        check(finalLaunch.starterPid == launch.starterPid &&
            Files.isSameFile(checkNotNull(finalLaunch.sandbox.diagnosticLogDirectory), logDirectory)) {
            "The Starter log lease changed during artifact collection"
        }
        saveProperties("ide-log-index.properties", logIndex)
        return savedFiles
    }

    fun captureUiHierarchy(name: String = "ui-hierarchy"): Path {
        val output = Files.createDirectories(artifactRoot.resolve(safeFileName(name)))
        session.requireDriverRootBinding()
        val driver = checkNotNull(session.diagnosticDriver) { "No connected Driver is available for hierarchy collection" }
        // 直接保存同一 Driver 的 Swing DOM，不经过 HTML 可视化或任何采屏入口。
        val hierarchy = driver.service(SwingHierarchyService::class).getSwingHierarchyAsDOM(null, false)
        check(hierarchy.isNotBlank()) { "The Driver returned an empty Swing hierarchy" }
        return Files.writeString(output.resolve("ui.xml"), hierarchy, UTF_8)
    }

    /** 保存成功路径的独立文档证据；采样失败保存后重抛诊断存储中的原 Throwable。 */
    fun captureDocumentationInvocation(name: String): Properties {
        val remote = remoteService()
        val requestId = UUID.randomUUID().toString()
        var primary: Throwable? = null
        try {
            val properties = decode(remote.documentationInvocationDiagnosticsWithProjectRead(requestId))
            saveProperties(safeFileName(name) + ".properties", properties)
            if (required(properties, "diagnostic.failureOperations").toInt() > 0) {
                remote.rethrowDiagnosticFailure(required(properties, "diagnostic.id"))
            }
            return properties
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            captureProjectReadExit(requestId, primary)
        }
    }

    /** 仅在可见文档断言失败后采样原光标，诊断自身的失败附到原断言。 */
    internal fun captureDocumentationFailure(name: String, failure: AssertionError) {
        try {
            captureDocumentationInvocation("$name-failure")
        } catch (diagnosticFailure: Throwable) {
            if (diagnosticFailure !== failure) failure.addSuppressed(diagnosticFailure)
        }
    }

    /** 原失败始终为 primary；每项采集失败附原 Throwable，并写出完整 cause/suppressed。 */
    fun captureFailure(failure: Throwable, testName: String = session.testName): Path {
        Files.createDirectories(artifactRoot)
        attachProblems(failure)
        val issues = mutableListOf<Pair<String, Throwable>>()
        fun collect(name: String, action: () -> Unit) {
            try {
                action()
            } catch (error: Throwable) {
                appendFailure(failure, error)
                session.recordDiagnosticFailure(error)
                issues += name to error
            }
        }
        if (screenshotsEnabled) collect("worker screenshot") { screenshot("failure-screenshot.png") }
        // 每项采样前重新核验，防止前一项采样期间 IDE 退出后继续发送 RPC。
        fun collectRemote(name: String, action: () -> Unit) {
            if (session.isDiagnosticConnectionAlive) collect(name, action)
        }
        collectRemote("driver process/desktop") { remoteDesktop(failure) }
        if (screenshotsEnabled) collectRemote("driver screenshot") { remoteScreenshot(failure) }
        collectRemote("UI hierarchy") { captureUiHierarchy("failure-ui-hierarchy") }
        collect("IDE logs") { collectIdeLogs() }
        attachProblems(failure)
        val manifest = artifactRoot.resolve("failure.txt")
        Files.writeString(manifest, buildString {
            appendLine("Test: $testName")
            appendLine("IDE: " + session.ideVersion)
            appendLine("Screenshots enabled: $screenshotsEnabled")
            appendLine("Failure:")
            appendLine(DesktopDiagnosticSnapshot.fullTrace(failure))
            if (issues.isNotEmpty()) {
                appendLine("Artifact collection issues:")
                issues.forEach { (name, error) ->
                    appendLine("Collection: $name")
                    appendLine(DesktopDiagnosticSnapshot.fullTrace(error))
                }
            }
        }, UTF_8)
        return manifest
    }

    private fun attachProblems(primary: Throwable) {
        session.diagnosticFailures.forEach { appendFailure(primary, it) }
    }

    private fun appendFailure(primary: Throwable, diagnosticFailure: Throwable) {
        if (primary !== diagnosticFailure && primary.suppressed.none { it === diagnosticFailure }) {
            primary.addSuppressed(diagnosticFailure)
        }
    }

    private fun diagnostic(name: String, primary: Throwable? = null, action: () -> Unit) {
        try {
            action()
        } catch (failure: Throwable) {
            recordProblem(name, failure, primary)
        }
    }

    internal fun recordProblem(name: String, failure: Throwable, primary: Throwable? = null) {
        session.recordDiagnosticFailure(failure)
        if (primary != null) appendFailure(primary, failure)
        try {
            Files.createDirectories(artifactRoot)
            Files.writeString(artifactRoot.resolve("err-${UUID.randomUUID().toString().take(8)}.txt"),
                "Operation: $name\n" + DesktopDiagnosticSnapshot.fullTrace(failure), UTF_8)
        } catch (writeFailure: Throwable) {
            appendFailure(failure, writeFailure)
            session.recordDiagnosticFailure(writeFailure)
            if (primary != null) appendFailure(primary, writeFailure)
        }
    }

    private fun saveProperties(name: String, properties: Properties): Path {
        Files.createDirectories(artifactRoot)
        val file = artifactRoot.resolve(safeFileName(name))
        Files.newBufferedWriter(file, UTF_8).use { properties.store(it, "UI test diagnostic metadata") }
        return file
    }

    private fun decode(text: String): Properties = Properties().also { it.load(StringReader(text)) }
    private fun required(properties: Properties, key: String): String =
        checkNotNull(properties.getProperty(key)) { "Missing UI diagnostic field: $key" }

    private fun safeFileName(name: String): String {
        val safe = name.replace(Regex("[^A-Za-z0-9_.-]"), "-").ifBlank { "screenshot" }
        if (safe.length <= 48) return safe
        val digest = DesktopDiagnosticSnapshot.sha256(name.toByteArray(UTF_8)).take(8)
        val extension = safe.substringAfterLast('.', "").take(16)
        return safe.take(24) + "-$digest" + if (extension.isEmpty()) "" else ".$extension"
    }
}
