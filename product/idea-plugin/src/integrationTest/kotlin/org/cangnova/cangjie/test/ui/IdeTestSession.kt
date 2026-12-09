package org.cangnova.cangjie.test.ui

import com.intellij.driver.client.Driver
import com.intellij.driver.sdk.ui.ui
import com.intellij.ide.starter.driver.engine.BackgroundRun
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 单个真实 IDEA 进程的测试会话。所有业务步骤都由测试者通过公开的控制器显式调用。
 * Driver 的实验性 UI API 被隔离在 [ui] 中，同时保留 [driver] 供自定义适配器使用。
 */
class IdeTestSession internal constructor(
    val testName: String,
    val ideVersion: String,
    private var artifactRoot: Path,
    private val startupTimeoutSeconds: Long,
    private val launcher: (Path?) -> BackgroundRun,
    private val sandboxDirectories: MutableList<IdeTestSandbox>,
) : AutoCloseable {
    private var backgroundRun: BackgroundRun? = null
    private var methodScope: MethodScope? = null
    private var initialProjectPath: Path? = null
    internal var currentProjectPath: Path? = null
        private set
    private val diagnosticProblems = CopyOnWriteArrayList<Throwable>()
    private val diagnosticFailureIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    internal fun consumeDiagnosticFailure(id: String): Boolean = diagnosticFailureIds.add(id)
    private var diagnosticLaunchNumber = 0
    internal var diagnosticLaunch: IdeDiagnosticLaunch? = null
        private set
    internal var diagnosticDriver: Driver? = null
        private set
    internal val isDiagnosticConnectionAlive: Boolean
        get() = backgroundRun?.process?.isAlive == true && diagnosticDriver?.isConnected == true
    internal val diagnosticFailures: List<Throwable> get() = diagnosticProblems.toList()

    internal fun recordDiagnosticFailure(failure: Throwable) {
        if (diagnosticProblems.none { it === failure }) diagnosticProblems += failure
    }

    private fun captureStartedProcess() {
        diagnosticLaunchNumber++
        try {
            val started = checkNotNull(backgroundRun) { "No Starter handle is available" }
            val pid = started.process.id.toLong()
            check(pid > 0) { "Invalid Starter process PID: $pid" }
            val sandbox = checkNotNull(sandboxDirectories.lastOrNull()) { "No Starter sandbox was recorded" }
            diagnosticLaunch = IdeDiagnosticLaunch(diagnosticLaunchNumber, pid, sandbox)
            diagnostics.captureWorkerLaunch()
        } catch (failure: Throwable) {
            diagnostics.recordProblem("launch-identity", failure)
            throw failure
        }
    }

    val driver: Driver
        get() = checkNotNull(backgroundRun) { "IDE session is not running" }.driver

    val ui: IdeUi
        get() = IdeUi(this)

    val windows: IdeWindows
        get() = IdeWindows(this)

    val remote: IdeRemoteAccess
        get() = IdeRemoteAccess(driver)

    val project: IdeProject
        get() = IdeProject(this)

    val editor: IdeEditor
        get() = IdeEditor(this)

    val actions: IdeActions
        get() = IdeActions(this)

    val keyboard: IdeKeyboard
        get() = IdeKeyboard(this)

    val mouse: IdeMouse
        get() = IdeMouse(this)

    val waits: IdeWaits
        get() = IdeWaits(this, Duration.ofSeconds(startupTimeoutSeconds))

    val diagnostics: IdeTestDiagnostics
        get() = IdeTestDiagnostics(this, artifactRoot)

    val hooks: IdeTestHooks
        get() = IdeTestHooks(this)

    /** Starter 为当前测试会话创建的配置、系统缓存和插件目录。关闭会话后会统一删除。 */
    val sandboxes: List<IdeTestSandbox>
        get() = sandboxDirectories.toList()

    val health: IdeSessionHealth
        get() = IdeSessionHealth(
            connected = driver.isConnected,
            productVersion = driver.getProductVersion().toString(),
        )

    internal fun start(projectPath: Path?) {
        initialProjectPath = projectPath
        currentProjectPath = projectPath
        Files.createDirectories(artifactRoot)
        backgroundRun = launcher(projectPath)
        captureStartedProcess()
        connectAndBindDriver()
    }

    /** 类级会话复用时，后续方法的夹具与诊断写入该次调用的独立目录。 */
    internal fun updateArtifactRoot(root: Path) {
        val invocationRoot = root.toAbsolutePath().normalize()
        Files.createDirectories(invocationRoot)
        artifactRoot = invocationRoot
    }

    internal fun restart(projectPath: Path?) {
        closeOwnedIde(checkNotNull(backgroundRun) { "IDE session is not running" })
        backgroundRun = null
        diagnosticDriver = null
        diagnosticLaunch = null
        backgroundRun = launcher(projectPath)
        currentProjectPath = projectPath
        captureStartedProcess()
        connectAndBindDriver()
    }

    private fun connectAndBindDriver() {
        waits.driverConnected()
        diagnosticDriver = driver
        requireDriverRootBinding()
        // JMX 就绪早于项目打开；带启动项目的会话必须完成项目屏障后才能向测试发布。
        if (currentProjectPath != null) waits.projectOpened()
    }

    /** 每次输入和退出使用本次真实 Starter 的 PID/config/system/log，不沿用旧窗口身份。 */
    internal fun requireDriverRootBinding(): IdeDiagnosticLaunch {
        try {
            diagnostics.captureLaunchBinding()
            return checkNotNull(diagnosticLaunch) { "No actual Starter launch identity is available" }
        } catch (failure: Throwable) {
            diagnosticDriver = null
            throw failure
        }
    }

    /** 未验证的 Driver 不能发送 exitApplication；只允许释放 launcher 实际持有的进程 handle。 */
    private fun closeOwnedIde(run: BackgroundRun) {
        val launch = checkNotNull(diagnosticLaunch) { "Cannot close an IDE without its actual Starter identity" }
        check(run.process.id.toLong() == launch.starterPid && launch.starterPid > 0) {
            "The owned Starter process handle changed before cleanup"
        }
        if (!run.process.isAlive) return
        var closeFailure: Throwable? = null
        try {
            if (isDiagnosticConnectionAlive) {
                requireDriverRootBinding()
                run.closeIdeAndWait(takeScreenshot = IdeTestDiagnostics.screenshotsEnabled)
            }
        } catch (failure: Throwable) {
            closeFailure = failure
        } finally {
            try {
                if (run.process.isAlive) run.process.kill()
                // 强制退出是清理协议的一部分；释放沙箱前必须等待真实 PID 消失。
                ProcessHandle.of(launch.starterPid).ifPresent { process ->
                    process.onExit().get(20, java.util.concurrent.TimeUnit.SECONDS)
                }
                check(!run.process.isAlive) { "Owned IDEA process did not exit: ${launch.starterPid}" }
            } catch (cleanupFailure: Throwable) {
                if (closeFailure == null) closeFailure = cleanupFailure else closeFailure?.addSuppressed(cleanupFailure)
            }
        }
        closeFailure?.let { throw it }
    }

    internal fun own(resource: AutoCloseable) {
        checkNotNull(methodScope) { "No active test method scope" }.own(resource)
    }

    internal fun beginMethod() {
        check(methodScope == null) { "The previous test method was not cleaned up" }
        methodScope = MethodScope(this)
    }

    internal fun endMethod() {
        val scope = methodScope ?: return
        methodScope = null
        scope.close()
    }

    internal fun onMethodClose(key: String, restore: () -> Unit) {
        checkNotNull(methodScope) { "No active test method scope" }.restoreOnce(key, restore)
    }

    internal fun resetMethodUi() {
        if (!isDiagnosticConnectionAlive) return
        keyboard.press(java.awt.event.KeyEvent.VK_ESCAPE)
        keyboard.press(java.awt.event.KeyEvent.VK_ESCAPE)
        if (ui.robot.searchContext.findAll("//div[@class='EditorTabs']//div[@class='EditorComponentImpl']").isNotEmpty()) {
            actions.invoke("CloseAllEditors")
        }
        if (currentProjectPath != initialProjectPath) restart(initialProjectPath)
    }

    internal fun createFixtureDirectory(name: String): Path {
        val safeName = name.replace(Regex("[^A-Za-z0-9_.-]"), "-").take(24)
        val fixtureRoot = Files.createDirectories(artifactRoot.resolve("projects"))
        return Files.createTempDirectory(fixtureRoot, "$safeName-").toAbsolutePath().normalize()
    }

    /** 在远程调用期间固定 Driver 返回的弱引用对象。 */
    fun <T> withRemoteContext(block: Driver.() -> T): T = driver.withContext(code = block)

    override fun close() {
        var cleanupFailure: Throwable? = null
        fun recordCleanupFailure(failure: Throwable) {
            if (cleanupFailure == null) cleanupFailure = failure else cleanupFailure?.addSuppressed(failure)
        }

        try { endMethod() } catch (failure: Throwable) { recordCleanupFailure(failure) }

        val runningIde = backgroundRun
        try {
            if (runningIde != null) closeOwnedIde(runningIde)
        } catch (ideCloseFailure: Throwable) {
            recordCleanupFailure(ideCloseFailure)
        }
        diagnosticDriver = null
        if (runningIde?.process?.isAlive == true) {
            recordCleanupFailure(IllegalStateException("The owned Starter process is still alive; its sandbox lease cannot be released"))
        } else {
            backgroundRun = null
            sandboxDirectories.asReversed().forEach { sandbox ->
                try {
                    deleteTree(sandbox.root)
                } catch (sandboxFailure: Throwable) {
                    recordCleanupFailure(sandboxFailure)
                }
            }
            sandboxDirectories.clear()
        }
        cleanupFailure?.let { throw it }
    }

    private fun deleteTree(root: Path) {
        if (!Files.exists(root)) return
        Files.walk(root).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
        }
    }
}

/** 单个 Starter 会话的隔离目录；测试结束时自动删除整个 [root]。 */
data class IdeTestSandbox(
    val root: Path,
    val configDirectory: Path,
    val systemDirectory: Path,
    val pluginsDirectory: Path,
) {
    /** 来自真实 IDERunContext.logsDir 的诊断目录；未捕获时不猜测 root/log。 */
    @Volatile internal var diagnosticLogDirectory: Path? = null
}

internal data class IdeDiagnosticLaunch(val number: Int, val starterPid: Long, val sandbox: IdeTestSandbox)

/** IDEA 的启动和 Driver 连接状态，可用于框架健康检查。 */
data class IdeSessionHealth(
    val connected: Boolean,
    val productVersion: String,
)

