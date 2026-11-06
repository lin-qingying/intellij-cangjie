package org.cangnova.cangjie.test.ui

import com.intellij.driver.client.Driver
import com.intellij.driver.client.ProjectRef
import com.intellij.driver.client.Remote
import com.intellij.driver.sdk.invokeAction
import com.intellij.driver.sdk.ui.ui
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.common.JEditorUiComponent
import com.intellij.ide.starter.driver.engine.BackgroundRun
import java.awt.Point
import java.awt.Robot
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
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
    private val artifactRoot: Path,
    private val startupTimeoutSeconds: Long,
    private val launcher: (Path?) -> BackgroundRun,
    private val sandboxDirectories: MutableList<IdeTestSandbox>,
) : AutoCloseable {
    private var backgroundRun: BackgroundRun? = null
    private val fixtures = CopyOnWriteArrayList<AutoCloseable>()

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
        get() = IdeKeyboard()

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
        Files.createDirectories(artifactRoot)
        backgroundRun = launcher(projectPath)
        waits.driverConnected()
    }

    internal fun restart(projectPath: Path?) {
        checkNotNull(backgroundRun) { "IDE session is not running" }.closeIdeAndWait()
        backgroundRun = null
        backgroundRun = launcher(projectPath)
        waits.driverConnected()
    }

    internal fun own(resource: AutoCloseable) {
        fixtures += resource
    }

    internal fun createFixtureDirectory(name: String): Path {
        val safeName = name.replace(Regex("[^A-Za-z0-9_.-]"), "-")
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

        val runningIde = backgroundRun
        backgroundRun = null
        try {
            runningIde?.closeIdeAndWait()
        } catch (ideCloseFailure: Throwable) {
            recordCleanupFailure(ideCloseFailure)
        }

        fixtures.asReversed().forEach { fixture ->
            try {
                fixture.close()
            } catch (fixtureFailure: Throwable) {
                recordCleanupFailure(fixtureFailure)
            }
        }
        fixtures.clear()

        sandboxDirectories.asReversed().forEach { sandbox ->
            try {
                deleteTree(sandbox.root)
            } catch (sandboxFailure: Throwable) {
                recordCleanupFailure(sandboxFailure)
            }
        }
        sandboxDirectories.clear()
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
)

/** IDEA 的启动和 Driver 连接状态，可用于框架健康检查。 */
data class IdeSessionHealth(
    val connected: Boolean,
    val productVersion: String,
)

/** 真实 IDE 中的项目与项目夹具 API。 */
class IdeProject internal constructor(private val session: IdeTestSession) {
    /** 在当前会话沙箱中创建项目夹具；项目目录由会话在关闭时清理。 */
    fun createFixture(name: String = "project"): IdeProjectFixture {
        val fixture = IdeProjectFixture.create(session, name)
        session.own(fixture)
        return fixture
    }

    /** 启动同一测试会话并打开指定本地项目；测试 UI 流程时可改用 [IdeUi] 与 [IdeKeyboard]。 */
    fun open(path: String) = open(Path.of(path))

    /** 启动同一测试会话并打开指定本地项目。 */
    fun open(path: Path) {
        val projectPath = path.toAbsolutePath().normalize()
        require(Files.isDirectory(projectPath)) { "IDE project directory does not exist: $projectPath" }
        session.restart(projectPath)
        session.waits.projectOpened()
    }

    /** 关闭当前项目并回到 IDEA 欢迎界面。 */
    fun close() {
        session.restart(null)
    }
}

/** 供测试者构造的临时 IDEA 项目目录。 */
class IdeProjectFixture private constructor(val root: Path) : AutoCloseable {
    fun writeFile(relativePath: String, content: String): Path {
        val target = root.resolve(relativePath).normalize()
        require(target.startsWith(root)) { "Project fixture file must stay under its root: $relativePath" }
        Files.createDirectories(target.parent)
        return Files.writeString(target, content)
    }

    fun createDirectory(relativePath: String): Path {
        val target = root.resolve(relativePath).normalize()
        require(target.startsWith(root)) { "Project fixture directory must stay under its root: $relativePath" }
        return Files.createDirectories(target)
    }

    override fun close() {
        if (!Files.exists(root)) return
        Files.walk(root).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
        }
    }

    companion object {
        internal fun create(session: IdeTestSession, name: String): IdeProjectFixture =
            IdeProjectFixture(session.createFixtureDirectory(name))
    }
}

/** 通过 Driver UI Robot 提供稳定定位器工厂，并保留底层 Driver UI 扩展能力。 */
class IdeUi internal constructor(private val session: IdeTestSession) {
    /** 以 Driver 的原生 UI Robot 访问窗口层级、弹窗、对话框、列表、树和工具窗口。 */
    val robot
        get() = session.driver.ui

    /** 按可访问名称、可见文本、组件类型或自定义 XPath 查找 UI 控件。 */
    fun find(locator: UiLocator) = robot.x(locator.toXPath())

    /** 用自定义 XPath 定位控件，适合页面对象和 Driver 扩展。 */
    fun find(xpath: String) = robot.x(xpath)

    /** 以调用者声明的 Page Object 类型和 XPath 构造页面对象。 */
    fun <T : UiComponent> pageObject(xpath: String, type: Class<T>): T = robot.x(xpath, type)

    /** 断言控件当前存在于可见界面。 */
    fun assertVisible(locator: UiLocator): UiComponent = find(locator).also { component ->
        if (!component.withComponent { it.isShowing() }) throw AssertionError("UI control is not visible: $locator")
    }

    /** 断言控件包含指定可见文本。 */
    fun assertText(locator: UiLocator, expected: String): UiComponent = find(locator).also { component ->
        if (!component.hasSubtext(expected)) throw AssertionError("UI control $locator does not contain '$expected'")
    }

    /** 断言控件当前拥有键盘焦点。 */
    fun assertFocused(locator: UiLocator): UiComponent = find(locator).also { component ->
        if (!component.isFocusOwner()) throw AssertionError("UI control is not focused: $locator")
    }

    /** 断言控件处于启用状态。 */
    fun assertEnabled(locator: UiLocator): UiComponent = find(locator).also { component ->
        if (!component.isEnabled()) throw AssertionError("UI control is disabled: $locator")
    }

    /** 以 IDE Action ID 执行平台或插件 Action。 */
    fun invokeAction(actionId: String) = session.driver.invokeAction(actionId)
}

/** 窗口、对话框、弹窗、工具窗口和组件树的 Driver 访问入口。 */
class IdeWindows internal constructor(private val session: IdeTestSession) {
    /** 返回原生层级操作器，可使用 `ideFrame`, `dialog`, `popup`, `tree` 与 `jBlist` 等 Driver API。 */
    val robot
        get() = session.driver.ui

    fun find(locator: UiLocator) = robot.x(locator.toXPath())

    fun assertVisible(locator: UiLocator): UiComponent = session.ui.assertVisible(locator)

    /** 读取可见窗口中的控件文本和嵌入编辑器内容，适用于宏展开等 IDE 弹窗。 */
    fun visibleContents(): List<String> =
        session.driver.service(RemoteUiTestHookService::class).visibleWindowContents().toList()

    /** 等待真实 UI 窗口出现满足条件的文本，并在超时时附上最后一次读取结果。 */
    fun waitForVisibleContent(
        timeout: Duration = Duration.ofSeconds(10),
        condition: (List<String>) -> Boolean,
    ): List<String> {
        require(!timeout.isNegative && !timeout.isZero) { "timeout must be positive" }
        var latestContents = emptyList<String>()
        try {
            session.waits.until("visible IDE window content", timeout) {
                latestContents = visibleContents()
                condition(latestContents)
            }
        } catch (failure: AssertionError) {
            throw AssertionError(
                "Timed out waiting for visible IDE window content; latestContents=$latestContents",
                failure,
            )
        }
        return latestContents
    }
}

/** IntelliJ 窗口控件定位器。 */
sealed interface UiLocator {
    fun toXPath(): String

    data class AccessibleName(val value: String) : UiLocator {
        override fun toXPath(): String = "//*[@accessiblename=${xpathLiteral(value)}]"
    }

    data class VisibleText(val value: String) : UiLocator {
        override fun toXPath(): String = "//*[@text=${xpathLiteral(value)} or @visible_text=${xpathLiteral(value)}]"
    }

    data class ComponentType(val qualifiedName: String) : UiLocator {
        override fun toXPath(): String = "//*[@class=${xpathLiteral(qualifiedName)}]"
    }

    data class XQuery(val expression: String) : UiLocator {
        override fun toXPath(): String = expression
    }
}

private fun xpathLiteral(value: String): String {
    if ('\'' !in value) return "'$value'"
    if ('"' !in value) return "\"$value\""
    val fragments = value.split('\'').joinToString(separator = ", \"'\", ") { "'$it'" }
    return "concat($fragments)"
}

/** 项目内文件的真实 IDE 编辑器控制器。 */
data class IdeEditorState(
    val filePath: String,
    val caretOffset: Int,
    val selectionStart: Int,
    val selectionEnd: Int,
    val documentLength: Int,
)

/** 实际系统鼠标映射到当前 IDEA 编辑器后的 PSI 位置。 */
data class IdeEditorPointerState(
    val filePath: String,
    val screenX: Int,
    val screenY: Int,
    val editorX: Int,
    val editorY: Int,
    val offset: Int,
    val elementClass: String,
    val elementText: String,
    val elementStartOffset: Int?,
    val elementEndOffset: Int?,
    val caretOffset: Int,
    val mouseEventTrace: List<String> = emptyList(),
)

/** 当前可见 Quick Documentation 弹窗中的可读内容。 */
data class IdeDocumentationPopupContent(
    val text: String,
    val html: String,
)

/** 宏快照发布、其高亮刷新屏障和当前 daemon analysis 状态。 */
data class IdeMacroSemanticAnalysisState(
    val snapshotPublished: Boolean,
    val refreshCompleted: Boolean,
    val refreshFailed: Boolean,
    val codeAnalysisRunning: Boolean,
)

class IdeEditor internal constructor(private val session: IdeTestSession) {
    /** 在当前 IDEA 项目中打开文件，并等待同一 selected TextEditor 指向该文件。 */
    fun openFile(path: String) {
        session.waits.projectOpened()
        val openedPath = Path.of(session.driver.service(RemoteUiTestHookService::class).openProjectFile(path))
            .toAbsolutePath()
            .normalize()
        session.waits.until("selected editor opens $openedPath", Duration.ofSeconds(20)) {
            runCatching { Path.of(state().filePath).toAbsolutePath().normalize() == openedPath }.getOrDefault(false)
        }
    }

    /** 在当前编辑器中输入文本。 */
    fun typeText(text: String) = session.keyboard.typeText(text)

    /** 当前 selected TextEditor 的状态，可用于诊断文件、caret 与文档长度。 */
    fun state(): IdeEditorState {
        val values = session.driver.service(RemoteUiTestHookService::class).selectedEditorState()
        check(values.size == 5) { "IDE returned an invalid selected editor state" }
        return IdeEditorState(
            filePath = values[0],
            caretOffset = values[1].toInt(),
            selectionStart = values[2].toInt(),
            selectionEnd = values[3].toInt(),
            documentLength = values[4].toInt(),
        )
    }

    /** 读取当前 selected TextEditor 的文档内容。 */
    fun text(): String = session.driver.service(RemoteUiTestHookService::class).selectedEditorText()

    /** 通过 XPath 读取指定 UI 编辑器，供多编辑器或自定义页面对象使用。 */
    fun text(xpath: String): String = component(xpath).text

    /** 在当前 selected TextEditor 的文档中设置内容。 */
    fun setText(text: String) =
        session.driver.service(RemoteUiTestHookService::class).setSelectedEditorText(text)

    /** 通过 XPath 设置指定 UI 编辑器内容。 */
    fun setText(text: String, xpath: String) {
        component(xpath).text = text
    }

    /** 返回当前 selected TextEditor 的选中文本；没有选区时返回 null。 */
    fun selectedText(): String? = session.driver.service(RemoteUiTestHookService::class).selectedEditorSelectedText()

    /** 通过 XPath 读取指定 UI 编辑器的选中文本。 */
    fun selectedText(xpath: String): String? = component(xpath).getSelection()

    /** 在当前 selected TextEditor 中移动 caret。 */
    fun moveCaretToOffset(offset: Int) =
        session.driver.service(RemoteUiTestHookService::class).moveSelectedEditorCaretToOffset(offset)

    /** 通过 XPath 移动指定 UI 编辑器的 caret。 */
    fun moveCaretToOffset(offset: Int, xpath: String) =
        component(xpath).moveCaretToOffset(offset)

    /** 断言当前 selected TextEditor 的文档内容。 */
    fun assertText(expected: String) {
        val actual = text()
        if (actual != expected) throw AssertionError("Editor text differs. Expected <$expected>, actual <$actual>")
    }

    /** 通过 XPath 断言指定 UI 编辑器的文档内容。 */
    fun assertText(expected: String, xpath: String): JEditorUiComponent =
        component(xpath).also { editor ->
            if (editor.text != expected) {
                throw AssertionError("Editor text differs. Expected <$expected>, actual <${editor.text}>")
            }
        }

    /** 断言键盘焦点位于当前 selected TextEditor。 */
    fun assertFocused() {
        val focused = session.driver.service(RemoteUiTestHookService::class).isSelectedEditorFocused()
        val windowActive = isWindowActive()
        if (!focused || !windowActive) {
            throw AssertionError("Selected IDE editor is not focused in an active window: windowActive=$windowActive; state=${state()}")
        }
    }

    /** 读取真实桌面上的 IDEA 主窗口状态；组件树焦点不代表窗口没有最小化。 */
    fun isWindowActive(): Boolean =
        session.driver.service(RemoteUiTestHookService::class).isSelectedEditorWindowActive()

    /** 当前 CangJie 与 IntelliJ daemon analysis 是否仍在处理编辑器内容。 */
    fun isCodeAnalysisRunning(): Boolean =
        session.driver.service(RemoteUiTestHookService::class).isCodeAnalysisRunning()

    /** 等待前通过宏服务读取当前源文件的语义快照与刷新屏障状态。 */
    fun macroSemanticAnalysisState(): IdeMacroSemanticAnalysisState {
        val values = session.driver.service(RemoteUiTestHookService::class).macroSemanticAnalysisState()
        check(values.size == 4) { "IDE returned an invalid macro semantic analysis state: ${values.toList()}" }
        return IdeMacroSemanticAnalysisState(
            snapshotPublished = values[0].toBooleanStrict(),
            refreshCompleted = values[1].toBooleanStrict(),
            refreshFailed = values[2].toBooleanStrict(),
            codeAnalysisRunning = values[3].toBooleanStrict(),
        )
    }

    /** 读取 caret PSI 链、文档 target 和 hover hint，供 Quick Documentation 失败诊断。 */
    fun documentationDiagnosticsAtCaret(): List<String> =
        session.driver.service(RemoteUiTestHookService::class).selectedEditorDocumentationDiagnostics().toList()

    /** 读取平台文档管理器、可见文档组件和原生前台窗口状态，不依赖截图判断悬浮结果。 */
    fun documentationPopupDiagnostics(): List<String> =
        session.driver.service(RemoteUiTestHookService::class).documentationPopupDiagnostics().toList()

    /** 通过 XPath 断言指定 UI 控件当前拥有键盘焦点。 */
    fun assertFocused(xpath: String): JEditorUiComponent =
        component(xpath).also { editor ->
            if (!editor.isFocusOwner()) throw AssertionError("Editor is not focused: $xpath")
        }

    /** 将真实鼠标移动到当前所选编辑器 caret 对应的屏幕坐标。 */
    fun hoverAtCaret(): IdeEditorPointerState {
        focus()
        check(isWindowActive()) { "The IDE main window is not active before moving the system pointer" }
        val traceService = session.driver.service(RemoteUiTestHookService::class)
        val quickDocumentationWasEnabled = isQuickDocumentationOnMouseOverEnabled()
        if (quickDocumentationWasEnabled) setQuickDocumentationOnMouseOver(false)
        var mouseTraceStarted = false
        try {
            session.mouse.wait(HOVER_REARM_DELAY_MILLIS)
            val safePoint = editorWindowSafePoint(traceService)
            session.mouse.moveTo(safePoint)
            session.mouse.wait(HOVER_DEPARTURE_DELAY_MILLIS)

            var coordinates: Array<Int>? = null
            var pointer: IdeEditorPointerState? = null
            var mouseEventTrace: List<String> = emptyList()
            var lastAttempt = "no mouse event was received"
            for (attempt in 0 until MAX_HOVER_TARGET_ATTEMPTS) {
                val currentCoordinates = stableCaretHoverLocations(traceService)
                val departure = Point(currentCoordinates[0], currentCoordinates[1])
                val target = Point(currentCoordinates[2], currentCoordinates[3])
                session.mouse.moveTo(departure)
                session.mouse.wait(HOVER_DEPARTURE_DELAY_MILLIS)

                traceService.beginSelectedEditorMouseEventTrace()
                mouseTraceStarted = true
                session.mouse.moveTo(target)
                session.mouse.wait(HOVER_DEPARTURE_DELAY_MILLIS)
                val currentPointer = session.mouse.selectedEditorTarget()
                val currentTrace = traceService.endSelectedEditorMouseEventTrace().toList()
                mouseTraceStarted = false

                val caretLeafHit = pointerHitsCaretElement(currentPointer, currentCoordinates)
                val eventHit = mouseEventTraceHitsPointerElement(currentTrace, currentPointer)
                val screenPointHit = pointerAtTargetScreenPoint(currentPointer, currentCoordinates)
                if (caretLeafHit && eventHit && screenPointHit && currentPointer.caretOffset == currentCoordinates[5]) {
                    coordinates = currentCoordinates
                    pointer = currentPointer
                    mouseEventTrace = currentTrace
                    break
                }

                lastAttempt = "coordinates=${currentCoordinates.toList()}, pointer=$currentPointer, " +
                    "eventTrace=$currentTrace, caretLeafHit=$caretLeafHit, " +
                    "screenPointHit=$screenPointHit, eventHit=$eventHit"
                session.mouse.moveTo(safePoint)
                session.mouse.wait(HOVER_DEPARTURE_DELAY_MILLIS)
            }

            checkNotNull(pointer) {
                "The IntelliJ editor mouse event did not reach the selected editor caret PSI after " +
                    "$MAX_HOVER_TARGET_ATTEMPTS visible, stable hover attempts; lastAttempt=$lastAttempt"
            }

            if (quickDocumentationWasEnabled) {
                session.mouse.moveTo(safePoint)
                session.mouse.wait(HOVER_DEPARTURE_DELAY_MILLIS)
                setQuickDocumentationOnMouseOver(true)

                var documentationHoverPointer: IdeEditorPointerState? = null
                for (attempt in 0 until MAX_HOVER_TARGET_ATTEMPTS) {
                    val currentCoordinates = stableCaretHoverLocations(traceService)
                    traceService.beginSelectedEditorMouseEventTrace()
                    mouseTraceStarted = true
                    session.mouse.moveTo(Point(currentCoordinates[2], currentCoordinates[3]))
                    session.mouse.wait(HOVER_REARM_DELAY_MILLIS)
                    val currentPointer = session.mouse.selectedEditorTarget()
                    val currentTrace = traceService.endSelectedEditorMouseEventTrace().toList()
                    mouseTraceStarted = false
                    val caretLeafHit = pointerHitsCaretElement(currentPointer, currentCoordinates)
                    val eventHit = mouseEventTraceHitsPointerElement(currentTrace, currentPointer)
                    val screenPointHit = pointerAtTargetScreenPoint(currentPointer, currentCoordinates)
                    if (caretLeafHit && eventHit && screenPointHit && currentPointer.caretOffset == currentCoordinates[5]) {
                        coordinates = currentCoordinates
                        pointer = currentPointer
                        mouseEventTrace = currentTrace
                        documentationHoverPointer = currentPointer
                        break
                    }

                    lastAttempt = "coordinates=${currentCoordinates.toList()}, pointer=$currentPointer, " +
                        "eventTrace=$currentTrace, caretLeafHit=$caretLeafHit, " +
                        "screenPointHit=$screenPointHit, eventHit=$eventHit"
                    setQuickDocumentationOnMouseOver(false)
                    session.keyboard.press(KeyEvent.VK_ESCAPE)
                    session.mouse.moveTo(safePoint)
                    session.mouse.wait(HOVER_DEPARTURE_DELAY_MILLIS)
                    setQuickDocumentationOnMouseOver(true)
                }
                checkNotNull(documentationHoverPointer) {
                    "Quick Documentation hover did not receive a mouse event on the selected caret PSI; " +
                        "lastAttempt=$lastAttempt"
                }
            }

            val finalPointer = checkNotNull(pointer)
            val finalCoordinates = checkNotNull(coordinates)
            check(isWindowActive()) {
                "The IDE main window lost foreground activation while moving the system pointer; pointer=$finalPointer; " +
                    "mouseEventTrace=$mouseEventTrace"
            }
            check(pointerHitsCaretElement(finalPointer, finalCoordinates)) {
                "The system pointer did not land on the selected editor caret PSI element; " +
                    "expectedOffset=${finalCoordinates[4]}; caretOffset=${finalCoordinates[5]}; " +
                    "screenGeometry=${finalCoordinates.drop(6)}; pointer=$finalPointer; mouseEventTrace=$mouseEventTrace"
            }
            check(pointerAtTargetScreenPoint(finalPointer, finalCoordinates)) {
                "The physical pointer did not reach the requested desktop coordinate; " +
                    "expected=(${finalCoordinates[2]}, ${finalCoordinates[3]}); " +
                    "actual=(${finalPointer.screenX}, ${finalPointer.screenY})"
            }
            return finalPointer.copy(mouseEventTrace = mouseEventTrace)
        } finally {
            if (mouseTraceStarted) runCatching { traceService.endSelectedEditorMouseEventTrace() }
            if (quickDocumentationWasEnabled && !isQuickDocumentationOnMouseOverEnabled()) {
                setQuickDocumentationOnMouseOver(true)
            }
        }
    }

    private fun stableCaretHoverLocations(traceService: RemoteUiTestHookService): Array<Int> {
        var latest = traceService.editorCaretHoverLocations()
        check(latest.size == HOVER_GEOMETRY_SIZE) {
            "IDE returned invalid selected editor hover coordinates: ${latest.toList()}"
        }
        var consecutiveStableSamples = 0
        repeat(MAX_HOVER_GEOMETRY_SAMPLES) {
            session.mouse.wait(HOVER_GEOMETRY_SAMPLE_DELAY_MILLIS)
            val current = traceService.editorCaretHoverLocations()
            check(current.size == HOVER_GEOMETRY_SIZE) {
                "IDE returned invalid selected editor hover coordinates: ${current.toList()}"
            }
            val targetVisible = current[HOVER_TARGET_VISIBLE_INDEX] == 1
            val scrollingFinished = current[HOVER_SCROLLING_FINISHED_INDEX] == 1
            val screenVisible = current[HOVER_SCREEN_VISIBLE_INDEX] == 1
            consecutiveStableSamples = if (
                targetVisible && scrollingFinished && screenVisible && current.contentEquals(latest)
            ) {
                consecutiveStableSamples + 1
            } else {
                0
            }
            latest = current
            if (consecutiveStableSamples >= REQUIRED_HOVER_GEOMETRY_STABLE_SAMPLES) return latest
        }
        throw AssertionError(
            "Selected editor caret hover geometry did not settle; samples=${MAX_HOVER_GEOMETRY_SAMPLES + 1}; " +
                "targetVisible=${latest[HOVER_TARGET_VISIBLE_INDEX] == 1}; " +
                "scrollingFinished=${latest[HOVER_SCROLLING_FINISHED_INDEX] == 1}; " +
                "screenVisible=${latest[HOVER_SCREEN_VISIBLE_INDEX] == 1}; " +
                "lastCoordinates=${latest.toList()}",
        )
    }

    private fun pointerHitsCaretElement(pointer: IdeEditorPointerState, coordinates: Array<Int>): Boolean {
        val elementStart = pointer.elementStartOffset
        val elementEnd = pointer.elementEndOffset
        return pointer.offset == coordinates[4] ||
            elementStart != null && elementEnd != null && coordinates[4] in elementStart until elementEnd
    }

    private fun pointerAtTargetScreenPoint(pointer: IdeEditorPointerState, coordinates: Array<Int>): Boolean =
        pointer.screenX == coordinates[2] && pointer.screenY == coordinates[3]

    private fun mouseEventTraceHitsPointerElement(
        eventTrace: List<String>,
        pointer: IdeEditorPointerState,
    ): Boolean {
        val elementStart = pointer.elementStartOffset ?: return false
        val elementEnd = pointer.elementEndOffset ?: return false
        val expectedLeaf = "leaf=${pointer.elementClass.substringAfterLast('.')};"
        return eventTrace.any { event ->
            if ("overText=true;" !in event || expectedLeaf !in event) return@any false
            val eventOffset = Regex("; offset=(\\d+);").find(event)?.groupValues?.get(1)?.toIntOrNull()
            val eventLeafStart = Regex("; leafStart=(\\d+);").find(event)?.groupValues?.get(1)?.toIntOrNull()
            val eventLeafEnd = Regex("; leafEnd=(\\d+);").find(event)?.groupValues?.get(1)?.toIntOrNull()
            eventOffset != null && eventOffset in elementStart until elementEnd &&
                eventLeafStart == elementStart && eventLeafEnd == elementEnd
        }
    }

    private fun editorWindowSafePoint(traceService: RemoteUiTestHookService): Point {
        val point = traceService.editorWindowSafePoint()
        check(point.size == 2) { "IDE returned an invalid editor window safe point: ${point.toList()}" }
        return Point(point[0], point[1])
    }

    /** 移动 caret 后将真实系统鼠标放到该字符中心并核验 PSI 命中位置。 */
    fun hoverAtOffset(offset: Int): IdeEditorPointerState {
        moveCaretToOffset(offset)
        return hoverAtCaret()
    }

    /** 将系统鼠标移到 IDEA 顶栏，离开编辑器 PSI 区域且不改变键盘焦点。 */
    fun movePointerAwayFromEditor() {
        val point = session.driver.service(RemoteUiTestHookService::class).editorWindowSafePoint()
        check(point.size == 2) { "IDE returned an invalid editor window safe point: ${point.toList()}" }
        session.mouse.moveTo(Point(point[0], point[1]))
    }

    /** 基于当前 selected TextEditor 的 DataContext 执行 Action。 */
    fun invokeAction(actionId: String, timeout: Duration = DEFAULT_ACTION_TIMEOUT) {
        require(!timeout.isNegative && !timeout.isZero) { "timeout must be positive" }
        val invoked = session.driver.service(RemoteUiTestHookService::class)
            .invokeActionInSelectedEditor(actionId, timeout.toMillis())
        check(invoked) { "IDE Action was not invoked in the selected editor: $actionId" }
    }

    /** 查询当前可见的文档弹窗；没有弹窗时返回 null。 */
    fun documentationPopup(): UiComponent? {
        val visible = session.driver.service(RemoteUiTestHookService::class).isDocumentationPopupVisible()
        if (!visible) return null
        val popup = runCatching { session.ui.find(DOCUMENTATION_POPUP_LOCATOR) }.getOrNull() ?: return null
        return popup
    }

    /** 等待当前文档弹窗出现并返回 Driver 组件，便于测试者自行读取内容或断言。 */
    fun waitForDocumentationPopup(timeout: Duration = DEFAULT_POPUP_TIMEOUT): UiComponent {
        require(!timeout.isNegative && !timeout.isZero) { "timeout must be positive" }
        var popup: UiComponent? = null
        session.waits.until("documentation popup", timeout) {
            popup = documentationPopup()
            popup != null
        }
        return checkNotNull(popup)
    }

    /** 等待当前文档弹窗关闭，可在 Escape 等关闭操作后确认 UI 已稳定。 */
    fun waitForDocumentationPopupHidden(timeout: Duration = DEFAULT_POPUP_TIMEOUT) {
        require(!timeout.isNegative && !timeout.isZero) { "timeout must be positive" }
        session.waits.until("documentation popup closes", timeout) {
            !session.driver.service(RemoteUiTestHookService::class).isDocumentationPopupVisible()
        }
    }

    /** 断言当前没有可见的文档弹窗。 */
    fun assertNoDocumentationPopup() {
        if (session.driver.service(RemoteUiTestHookService::class).isDocumentationPopupVisible()) {
            throw AssertionError("A documentation popup is still visible: ${documentationPopupContent()}")
        }
    }

    /** 读取当前可见文档弹窗的完整文本和 HTML；没有弹窗时返回 null。 */
    fun documentationPopupContent(): IdeDocumentationPopupContent? =
        session.driver.service(RemoteUiTestHookService::class).documentationPopupContent()?.also {
            check(it.size == 2) { "IDE returned invalid documentation popup content" }
        }?.let { IdeDocumentationPopupContent(text = it[0], html = it[1]) }

    /** 读取所有可见 Quick Documentation 弹窗，防止过期弹窗排在当前目标之前。 */
    fun documentationPopupContents(): List<IdeDocumentationPopupContent> {
        val values = session.driver.service(RemoteUiTestHookService::class).documentationPopupContents()
        check(values.size % 2 == 0) { "IDE returned an incomplete documentation popup content pair" }
        return values.asList().chunked(2).map { (text, html) -> IdeDocumentationPopupContent(text, html) }
    }

    /** 设置被测 IDEA 的 mouseover Quick Documentation 开关并返回实际状态。 */
    fun setQuickDocumentationOnMouseOver(enabled: Boolean): Boolean =
        session.driver.service(RemoteUiTestHookService::class).setQuickDocumentationOnMouseOver(enabled)

    /** 读取被测 IDEA 的 mouseover Quick Documentation 开关。 */
    fun isQuickDocumentationOnMouseOverEnabled(): Boolean =
        session.driver.service(RemoteUiTestHookService::class).isQuickDocumentationOnMouseOverEnabled()

    /** 等待弹窗内容可读且满足调用者条件，并返回完整文本和 HTML。 */
    fun waitForDocumentationPopupContent(
        timeout: Duration = DEFAULT_POPUP_TIMEOUT,
        condition: (IdeDocumentationPopupContent) -> Boolean = { true },
    ): IdeDocumentationPopupContent {
        require(!timeout.isNegative && !timeout.isZero) { "timeout must be positive" }
        var content: IdeDocumentationPopupContent? = null
        val observedContents = ArrayDeque<IdeDocumentationPopupContent>()
        try {
            session.waits.untilResponsive(
                "readable documentation popup content",
                timeout,
                Duration.ofMillis(50),
            ) {
                val currentContents = documentationPopupContents()
                currentContents.forEach { current ->
                    if (observedContents.size == MAX_DOCUMENTATION_CONTENT_SAMPLES) observedContents.removeFirst()
                    observedContents.addLast(current)
                }
                content = currentContents.firstOrNull(condition)
                content != null
            }
        } catch (failure: AssertionError) {
            val editorState = runCatching { state() }.getOrNull()
            val popupVisible = runCatching { documentationPopup() != null }.getOrDefault(false)
            val latestContents = runCatching { documentationPopupContents() }.getOrNull()
            val popupDiagnostics = runCatching { documentationPopupDiagnostics().joinToString("; ") }
                .getOrElse { "<${it.javaClass.name}: ${it.message}>" }
            throw AssertionError(
                "Timed out waiting for readable documentation popup content; " +
                    "popupVisible=$popupVisible; editorState=$editorState; latestContents=$latestContents; " +
                    "observedContents=${observedContents.toList()}; " +
                    "popupDiagnostics=$popupDiagnostics",
                failure,
            )
        }
        return checkNotNull(content)
    }

    /** 请求 IDEA 将当前项目的所选文本编辑器设为真实键盘焦点，并等待焦点进入编辑器组件树。 */
    fun focus(timeout: Duration = DEFAULT_FOCUS_TIMEOUT) {
        require(!timeout.isNegative && !timeout.isZero) { "timeout must be positive" }
        val focused = session.driver.service(RemoteUiTestHookService::class)
            .requestEditorFocus(timeout.toMillis())
        val windowActive = isWindowActive()
        if (!focused || !windowActive) {
            throw AssertionError("IDE editor did not receive focus in an active foreground window within $timeout: windowActive=$windowActive")
        }
    }

    /** 通过 IDE 的全选和复制快捷键读取当前编辑器文本。 */
    fun copyAllText(): String {
        session.keyboard.press(KeyEvent.VK_CONTROL, KeyEvent.VK_A)
        session.keyboard.press(KeyEvent.VK_CONTROL, KeyEvent.VK_C)
        return session.keyboard.readClipboardText()
    }

    /** 替换当前编辑器中的全部文本。 */
    fun replaceAllText(text: String) {
        setText(text)
    }

    private fun component(xpath: String): JEditorUiComponent =
        session.ui.robot.x(xpath, JEditorUiComponent::class.java)

    private companion object {
        val DOCUMENTATION_POPUP_LOCATOR = UiLocator.XQuery("//div[contains(@class, 'DocumentationPopupPane')]")
        val DEFAULT_FOCUS_TIMEOUT: Duration = Duration.ofSeconds(5)
        val DEFAULT_POPUP_TIMEOUT: Duration = Duration.ofSeconds(10)
        val DEFAULT_ACTION_TIMEOUT: Duration = Duration.ofSeconds(10)
        const val HOVER_REARM_DELAY_MILLIS = 600
        const val HOVER_DEPARTURE_DELAY_MILLIS = 50
        const val HOVER_GEOMETRY_SAMPLE_DELAY_MILLIS = 50
        const val HOVER_GEOMETRY_SIZE = 25
        const val HOVER_TARGET_VISIBLE_INDEX = 22
        const val HOVER_SCROLLING_FINISHED_INDEX = 23
        const val HOVER_SCREEN_VISIBLE_INDEX = 24
        const val REQUIRED_HOVER_GEOMETRY_STABLE_SAMPLES = 2
        const val MAX_HOVER_GEOMETRY_SAMPLES = 10
        const val MAX_HOVER_TARGET_ATTEMPTS = 5
        const val MAX_DOCUMENTATION_CONTENT_SAMPLES = 30
    }
}

/** Action System 的通用 API。 */
class IdeActions internal constructor(private val session: IdeTestSession) {
    fun invoke(actionId: String) = session.driver.invokeAction(actionId)
}

/** 真实桌面键盘 API；文本通过系统剪贴板输入，支持 Unicode 和路径字符。 */
class IdeKeyboard internal constructor(private val robot: Robot = Robot()) {
    fun press(vararg keyCodes: Int) {
        keyCodes.forEach(robot::keyPress)
        keyCodes.reversedArray().forEach(robot::keyRelease)
        robot.waitForIdle()
    }

    /** 按住指定修饰键执行 UI 操作，并在操作结束后确保释放，供 Ctrl/Cmd hover 等交互复用。 */
    fun <T> withKeysDown(vararg keyCodes: Int, action: () -> T): T {
        require(keyCodes.isNotEmpty()) { "At least one key must be held down" }
        val distinctKeyCodes = keyCodes.distinct()
        distinctKeyCodes.forEach(robot::keyPress)
        robot.waitForIdle()
        return try {
            action()
        } finally {
            distinctKeyCodes.asReversed().forEach(robot::keyRelease)
            robot.waitForIdle()
        }
    }

    fun typeText(text: String) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
        press(KeyEvent.VK_CONTROL, KeyEvent.VK_V)
    }

    fun readClipboardText(): String =
        Toolkit.getDefaultToolkit().systemClipboard.getData(java.awt.datatransfer.DataFlavor.stringFlavor) as String
}

/** 真实桌面鼠标 API；坐标使用与 Component.locationOnScreen 和 MouseInfo.location 相同的 AWT 屏幕坐标系。 */
class IdeMouse internal constructor(
    private val session: IdeTestSession,
    private val robot: Robot = Robot(),
) {
    fun moveTo(point: Point) = robot.mouseMove(point.x, point.y)

    fun wait(milliseconds: Int) {
        require(milliseconds >= 0) { "milliseconds must not be negative" }
        robot.delay(milliseconds)
        robot.waitForIdle()
    }

    /** 返回系统指针当前屏幕坐标。 */
    fun currentPosition(): Point =
        java.awt.MouseInfo.getPointerInfo()?.location ?: error("The desktop pointer location is unavailable")

    /** 读取实际鼠标在所选 IDE 编辑器中的屏幕坐标、字符偏移和 PSI 叶节点。 */
    fun selectedEditorTarget(): IdeEditorPointerState {
        val values = session.driver.service(RemoteUiTestHookService::class).inspectPointerAtSelectedEditor()
        check(values.size == 11) { "IDE returned invalid editor pointer state" }
        return IdeEditorPointerState(
            filePath = values[0],
            screenX = values[1].toInt(),
            screenY = values[2].toInt(),
            editorX = values[3].toInt(),
            editorY = values[4].toInt(),
            offset = values[5].toInt(),
            elementClass = values[6],
            elementText = values[7],
            elementStartOffset = values[8].toIntOrNull(),
            elementEndOffset = values[9].toIntOrNull(),
            caretOffset = values[10].toInt(),
        )
    }

    /** 基于真实系统屏幕坐标判断鼠标是否位于 selected editor 的可见内容组件内。 */
    fun isSystemPointerOverSelectedEditor(): Boolean =
        session.driver.service(RemoteUiTestHookService::class).isSystemPointerOverSelectedEditor()

    /** 先移离目标至少 4 像素，再移到目标并等待 AWT 处理两次鼠标移动事件。 */
    fun hover(point: Point) {
        val departure = Point(if (point.x >= 4) point.x - 4 else point.x + 4, point.y)
        hover(departure, point)
    }

    /** 先离开原 PSI，再用真实系统鼠标事件直接进入目标并停留，避免路径中间的 PSI 触发竞争文档请求。 */
    fun hover(departure: Point, target: Point) {
        require(departure != target) { "Hover departure and target must differ" }
        robot.mouseMove(departure.x, departure.y)
        robot.waitForIdle()
        robot.delay(HOVER_DEPARTURE_DELAY_MILLIS)
        robot.mouseMove(target.x, target.y)
        robot.waitForIdle()
        robot.delay(HOVER_ARRIVAL_DELAY_MILLIS)
        robot.waitForIdle()
    }

    fun click(point: Point, button: Int = InputEvent.BUTTON1_DOWN_MASK) {
        moveTo(point)
        robot.mousePress(button)
        robot.mouseRelease(button)
    }

    fun doubleClick(point: Point, button: Int = InputEvent.BUTTON1_DOWN_MASK) {
        click(point, button)
        click(point, button)
    }

    fun scroll(amount: Int) = robot.mouseWheel(amount)

    private companion object {
        const val HOVER_DEPARTURE_DELAY_MILLIS = 50
        const val HOVER_ARRIVAL_DELAY_MILLIS = 0
    }
}

/** 带超时的 IDE 状态等待器。 */
class IdeWaits internal constructor(
    private val session: IdeTestSession,
    private val defaultTimeout: Duration,
) {
    fun driverConnected(timeout: Duration = defaultTimeout) {
        await("Driver connection", timeout) { session.driver.isConnected }
    }

    fun projectOpened(timeout: Duration = defaultTimeout) {
        await("IDE project open", timeout) {
            session.driver.service(RemoteProjectManager::class).getOpenProjects().isNotEmpty()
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

/** Driver 的远程服务映射：测试者以自己的 `@Remote` 接口实现类型安全的插件服务访问。 */
class IdeTestHooks internal constructor(private val session: IdeTestSession) {
    fun invoke(id: String, payload: String = "{}"): String =
        session.driver.service(RemoteUiTestHookService::class).invoke(id, payload)

    fun registeredIds(): List<String> =
        session.driver.service(RemoteUiTestHookService::class).registeredIds().toList()
}

/** 使用测试者声明的 `@Remote` 接口调用 IDE 服务和静态 utility。 */
class IdeRemoteAccess internal constructor(@PublishedApi internal val driver: Driver) {
    fun <T : Any> service(type: kotlin.reflect.KClass<T>): T = driver.service(type)

    fun <T : Any> service(type: kotlin.reflect.KClass<T>, project: ProjectRef): T = driver.service(type, project)

    fun <T : Any> utility(type: kotlin.reflect.KClass<T>): T = driver.utility(type)
}

@Remote(
    value = "org.cangnova.cangjie.test.ui.hooks.UiTestHookService",
    plugin = "org.cangnova.cangjie.ui.test.hooks",
)
private interface RemoteUiTestHookService {
    fun invoke(id: String, payload: String): String
    fun registeredIds(): Array<String>
    fun openProjectFile(path: String): String
    fun requestEditorFocus(timeoutMillis: Long): Boolean
    fun editorCaretHoverLocations(): Array<Int>
    fun beginSelectedEditorMouseEventTrace()
    fun endSelectedEditorMouseEventTrace(): Array<String>
    fun editorWindowSafePoint(): Array<Int>
    fun inspectPointerAtSelectedEditor(): Array<String>
    fun isSystemPointerOverSelectedEditor(): Boolean
    fun selectedEditorState(): Array<String>
    fun selectedEditorText(): String
    fun selectedEditorSelectedText(): String?
    fun moveSelectedEditorCaretToOffset(offset: Int)
    fun setSelectedEditorText(text: String)
    fun invokeActionInSelectedEditor(actionId: String, timeoutMillis: Long): Boolean
    fun isSelectedEditorFocused(): Boolean
    fun documentationPopupContent(): Array<String>?
    fun documentationPopupContents(): Array<String>
    fun visibleWindowContents(): Array<String>
    fun documentationPopupDiagnostics(): Array<String>
    fun selectedEditorDocumentationDiagnostics(): Array<String>
    fun isDocumentationPopupVisible(): Boolean
    fun setQuickDocumentationOnMouseOver(enabled: Boolean): Boolean
    fun isQuickDocumentationOnMouseOverEnabled(): Boolean
    fun isSelectedEditorWindowActive(): Boolean
    fun isCodeAnalysisRunning(): Boolean
    fun macroSemanticAnalysisState(): Array<String>
}

@Remote("com.intellij.openapi.project.ProjectManager")
private interface RemoteProjectManager {
    fun getOpenProjects(): Array<RemoteProject>
}

@Remote("com.intellij.openapi.project.Project")
private interface RemoteProject

