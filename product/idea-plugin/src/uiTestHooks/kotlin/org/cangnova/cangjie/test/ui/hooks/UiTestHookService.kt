@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaPlatformInterface::class,
    org.cangnova.cangjie.analysis.low.level.api.cfir.LLCfirInternals::class,
)

package org.cangnova.cangjie.test.ui.hooks

import com.intellij.ide.DataManager
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.lang.documentation.ide.impl.DocumentationManager
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.analysis.api.projectStructure.CaModuleProvider
import org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirResolvableModuleSession
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSessionCache
import org.cangnova.cangjie.macro.analysis.MacroSemanticHighlightingRefreshService
import org.cangnova.cangjie.psi.CjFile
import com.sun.jna.Native
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinUser
import java.awt.Component
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.Robot
import java.awt.KeyboardFocusManager
import java.awt.Point
import java.awt.Rectangle
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.nio.file.Path
import com.sun.jna.ptr.IntByReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.swing.AbstractButton
import javax.swing.JEditorPane
import javax.swing.JLabel
import javax.swing.SwingUtilities
import javax.swing.text.JTextComponent

/** 测试 hooks 的 IDE 内部入口，通过 Driver 远程接口调用。 */
class UiTestHookService {
    private val activeEditorMouseTrace = AtomicReference<EditorMouseEventTrace?>()

    fun registeredIds(): Array<String> = UI_TEST_HOOK_EP.extensionList.map(UiTestHook::id).toTypedArray()

    fun invoke(id: String, payload: String): String =
        UI_TEST_HOOK_EP.extensionList.single { it.id == id }.invoke(payload)

    /** 在当前打开的项目中打开文件并返回 IDE VirtualFile 的规范路径。 */
    fun openProjectFile(path: String): String {
        val openedPathReference = AtomicReference<String>()
        ApplicationManager.getApplication().invokeAndWait {
            val project = currentProject()
            val requestedPath = Path.of(path)
            val projectBasePath = project.basePath?.let(Path::of)
                ?: error("The active project does not have a base path")
            val resolvedPath = (if (requestedPath.isAbsolute) requestedPath else projectBasePath.resolve(requestedPath))
                .toAbsolutePath()
                .normalize()
            val file = LocalFileSystem.getInstance().refreshAndFindFileByPath(resolvedPath.toString())
                ?: error("IDE virtual file system cannot find $resolvedPath")
            FileEditorManager.getInstance(project).openFile(file, true)
            openedPathReference.set(file.path)
        }
        return checkNotNull(openedPathReference.get()) { "IDE did not open $path" }
    }

    /** 请求当前项目所选编辑器获得真实键盘焦点，并等待焦点进入 Editor 组件树。 */
    fun requestEditorFocus(timeoutMillis: Long): Boolean {
        require(timeoutMillis > 0) { "timeoutMillis must be positive" }

        val targetReference = AtomicReference<EditorFocusTarget>()
        val activationPointReference = AtomicReference<Point>()
        ApplicationManager.getApplication().invokeAndWait {
            val target = selectedEditorTarget()
            targetReference.set(target)
            activationPointReference.set(activateIdeWindow(target.editor))
        }

        val activationPoint = checkNotNull(activationPointReference.get()) { "The IDE activation point was not resolved" }
        val target = checkNotNull(targetReference.get()) { "The selected editor focus target was not resolved" }
        val robot = Robot()
        var lastFocusState: EditorWindowFocusState? = null
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (System.nanoTime() < deadline) {
            ApplicationManager.getApplication().invokeAndWait {
                val window = SwingUtilities.getWindowAncestor(target.editor.contentComponent)
                    ?: error("The selected editor is not attached to an IDE window")
                restoreIdeWindow(window)
                IdeFocusManager.getInstance(target.project)
                    .requestFocusInProject(target.editor.contentComponent, target.project)
                lastFocusState = editorWindowFocusState(target)
            }
            if (lastFocusState?.isReady == true) return true

            robot.mouseMove(activationPoint.x, activationPoint.y)
            robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
            robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
            robot.waitForIdle()
            robot.delay(FOCUS_ACTIVATION_RETRY_DELAY_MILLIS)
        }
        return false
    }

    /** 当前 selected TextEditor 的文档、文件和 caret 状态，避免 UI XPath 选中另一个编辑器。 */
    fun selectedEditorState(): Array<String> {
        val stateReference = AtomicReference<Array<String>>()
        ApplicationManager.getApplication().invokeAndWait {
            val target = selectedEditorTarget()
            val editor = target.editor
            val file = FileDocumentManager.getInstance().getFile(editor.document)
                ?: error("The selected editor document is not associated with a file")
            stateReference.set(
                arrayOf(
                    file.path,
                    editor.caretModel.offset.toString(),
                    editor.selectionModel.selectionStart.toString(),
                    editor.selectionModel.selectionEnd.toString(),
                    editor.document.textLength.toString(),
                ),
            )
        }
        return checkNotNull(stateReference.get()) { "The selected editor state was not resolved" }
    }

    /** 读取当前 selected TextEditor 的真实文档内容。 */
    fun selectedEditorText(): String {
        val textReference = AtomicReference<String>()
        ApplicationManager.getApplication().invokeAndWait {
            textReference.set(selectedEditorTarget().editor.document.text)
        }
        return checkNotNull(textReference.get()) { "The selected editor text was not resolved" }
    }

    /** 读取 caret 位置的 PSI 祖先链、文档 target 和 hover hint，区分目标查找与文档渲染故障。 */
    fun selectedEditorDocumentationDiagnostics(): Array<String> {
        val contextReference = AtomicReference<DocumentationDiagnosticsContext>()
        ApplicationManager.getApplication().invokeAndWait {
            val target = selectedEditorTarget()
            val editor = target.editor
            val caretOffset = editor.caretModel.offset.coerceIn(0, editor.document.textLength)
            val psiFile = PsiDocumentManager.getInstance(target.project).getPsiFile(editor.document)
                ?: error("The selected editor document has no PSI file")
            val leaf = psiFile.findElementAt(caretOffset.coerceAtMost((editor.document.textLength - 1).coerceAtLeast(0)))
            val ancestry = generateSequence(leaf as PsiElement?) { it.parent }
                .take(8)
                .joinToString(" -> ") { element ->
                    "${element.javaClass.name}:${element.text.replace('\n', ' ').take(80)}"
                }
            contextReference.set(
                DocumentationDiagnosticsContext(
                    project = target.project,
                    editor = editor,
                    psiFile = psiFile,
                    caretOffset = caretOffset,
                    filePath = psiFile.virtualFile?.path ?: psiFile.name,
                    psiAncestry = ancestry,
                ),
            )
        }
        val context = checkNotNull(contextReference.get()) { "The selected editor documentation diagnostics were not resolved" }
        return DumbService.getInstance(context.project).runReadActionInSmartMode(Computable {
            val targets = IdeDocumentationTargetProvider.getInstance(context.project)
                .documentationTargets(context.editor, context.psiFile, context.caretOffset)
            arrayOf(
                "file=${context.filePath}",
                "caretOffset=${context.caretOffset}",
                "psiAncestry=${context.psiAncestry}",
                "targetCount=${targets.size}",
            ) + targets.map { documentationTarget ->
                val hint = runCatching { documentationTarget.computeDocumentationHint() }
                    .fold(
                        onSuccess = { it ?: "<null>" },
                        onFailure = { "<${it.javaClass.name}: ${it.message}>" },
                    )
                "target=${documentationTarget.javaClass.name}; hint=$hint"
            }.toTypedArray()
        })
    }

    /** 读取当前 selected TextEditor 的选区内容；没有选区时返回 null。 */
    fun selectedEditorSelectedText(): String? {
        val textReference = AtomicReference<String?>()
        ApplicationManager.getApplication().invokeAndWait {
            textReference.set(selectedEditorTarget().editor.selectionModel.selectedText)
        }
        return textReference.get()
    }

    /** 在当前 selected TextEditor 中移动 caret，并滚动到目标位置。 */
    fun moveSelectedEditorCaretToOffset(offset: Int) {
        ApplicationManager.getApplication().invokeAndWait {
            val target = selectedEditorTarget()
            require(offset in 0..target.editor.document.textLength) {
                "Caret offset $offset is outside the selected editor document of length ${target.editor.document.textLength}"
            }
            target.editor.caretModel.moveToOffset(offset)
            target.editor.scrollingModel.scrollToCaret(com.intellij.openapi.editor.ScrollType.CENTER)
        }
    }

    /** 在当前 selected TextEditor 中替换文档内容。 */
    fun setSelectedEditorText(text: String) {
        ApplicationManager.getApplication().invokeAndWait {
            val target = selectedEditorTarget()
            WriteCommandAction.runWriteCommandAction(target.project) {
                target.editor.document.setText(text)
                target.editor.caretModel.moveToOffset(0)
            }
        }
    }

    /** 基于 selected TextEditor 组件自身的 DataContext 执行 IDE Action。 */
    fun invokeActionInSelectedEditor(actionId: String, timeoutMillis: Long): Boolean {
        require(actionId.isNotBlank()) { "actionId must not be blank" }
        require(timeoutMillis > 0) { "timeoutMillis must be positive" }

        val callbackReference = AtomicReference<com.intellij.openapi.util.ActionCallback>()
        ApplicationManager.getApplication().invokeAndWait {
            val target = selectedEditorTarget()
            val action = ActionManager.getInstance().getAction(actionId)
                ?: error("IDE Action was not found: $actionId")
            callbackReference.set(
                ActionManager.getInstance().tryToExecute(
                    action,
                    null,
                    target.editor.contentComponent,
                    ActionPlaces.UNKNOWN,
                    true,
                ),
            )
        }
        val callback = checkNotNull(callbackReference.get()) { "IDE Action was not invoked: $actionId" }
        check(callback.waitFor(timeoutMillis)) { "IDE Action did not finish within ${timeoutMillis}ms: $actionId" }
        check(!callback.isRejected) { "IDE Action was rejected in the selected editor context: $actionId" }
        return true
    }

    /** 判断焦点是否在当前 selected TextEditor 组件树中。 */
    fun isSelectedEditorFocused(): Boolean {
        val focusedReference = AtomicReference<Boolean>()
        ApplicationManager.getApplication().invokeAndWait {
            val target = selectedEditorTarget()
            focusedReference.set(editorWindowFocusState(target).isReady)
        }
        return checkNotNull(focusedReference.get()) { "The selected editor focus state was not resolved" }
    }

    /** 判断 IDEA 主窗口是否真实显示、未最小化且位于前台。 */
    fun isSelectedEditorWindowActive(): Boolean {
        val activeReference = AtomicReference<Boolean>()
        ApplicationManager.getApplication().invokeAndWait {
            val target = selectedEditorTarget()
            val state = editorWindowFocusState(target)
            activeReference.set(state.isWindowActive)
        }
        return checkNotNull(activeReference.get()) { "The selected editor window state was not resolved" }
    }

    /** 读取当前项目 code insight daemon 状态，供真实 UI 测试等待异步分析收敛。 */
    fun isCodeAnalysisRunning(): Boolean {
        val runningReference = AtomicReference<Boolean>()
        ApplicationManager.getApplication().invokeAndWait {
            runningReference.set(DaemonCodeAnalyzer.getInstance(currentProject()).isRunning)
        }
        return checkNotNull(runningReference.get()) { "The code analysis state was not resolved" }
    }

    /** 暴露宏语义快照及其高亮刷新屏障，确保产品测试等待实际宏构建完成。 */
    fun macroSemanticAnalysisState(): Array<String> {
        val targetReference = AtomicReference<Pair<Project, LLCfirResolvableModuleSession>>()
        ApplicationManager.getApplication().invokeAndWait {
            val target = selectedEditorTarget()
            val file = PsiDocumentManager.getInstance(target.project).getPsiFile(target.editor.document) as? CjFile
                ?: error("The selected editor is not a CangJie source file")
            val module = CaModuleProvider.getModule(target.project, file, useSiteModule = null) as? CaSourceModule
                ?: error("No CangJie source module owns the selected editor file: ${file.virtualFile?.path}")
            val session = ReadAction.compute<LLCfirResolvableModuleSession?, RuntimeException> {
                LLCfirSessionCache.getInstance(target.project).getSession(module) as? LLCfirResolvableModuleSession
            } ?: error("The selected CangJie source module has no resolvable LL-CFIR session")
            targetReference.set(target.project to session)
        }

        val (project, session) = checkNotNull(targetReference.get()) { "The macro source session was not resolved" }
        val refreshCompletion = MacroSemanticHighlightingRefreshService.getInstance(project).refreshCompletion(session)
        val snapshotPublished = ReadAction.compute<Boolean, RuntimeException> {
            session.macroSemanticSnapshot != null
        }
        val analysisRunning = AtomicReference<Boolean>()
        ApplicationManager.getApplication().invokeAndWait {
            analysisRunning.set(DaemonCodeAnalyzer.getInstance(project).isRunning)
        }
        return arrayOf(
            snapshotPublished.toString(),
            refreshCompletion.isDone.toString(),
            refreshCompletion.isCompletedExceptionally.toString(),
            checkNotNull(analysisRunning.get()).toString(),
        )
    }

    /** 读取当前 caret 的 AWT 屏幕坐标，供桌面 Robot 执行鼠标悬停。 */
    fun editorCaretHoverLocations(): Array<Int> {
        val locationReference = AtomicReference<Point>()
        val departureReference = AtomicReference<Point>()
        val geometryReference = AtomicReference<IntArray>()
        val offsetsReference = AtomicReference<IntArray>()
        ApplicationManager.getApplication().invokeAndWait {
            val target = selectedEditorTarget()
            val editor = target.editor
            val contentComponent = editor.contentComponent
            check(contentComponent.isShowing) { "The selected editor content component is not showing" }

            val documentLength = editor.document.textLength
            require(documentLength > 0) { "The selected editor does not contain a character to hover" }
            val caretOffset = editor.caretModel.offset.coerceIn(0, documentLength)
            val characterOffset = if (caretOffset < documentLength) caretOffset else caretOffset - 1
            offsetsReference.set(intArrayOf(characterOffset, caretOffset))
            val characterStart = editor.offsetToXY(characterOffset)
            val characterEnd = editor.offsetToXY(characterOffset + 1)
            val characterOnSameVisualLine = characterStart.y == characterEnd.y
            val characterBoundsX = if (characterOnSameVisualLine) {
                characterStart.x.coerceAtMost(characterEnd.x)
            } else {
                characterStart.x
            }
            val characterWidth = if (characterOnSameVisualLine) {
                kotlin.math.abs(characterEnd.x - characterStart.x)
            } else {
                1
            }.coerceAtLeast(1)
            val characterBounds = Rectangle(
                characterBoundsX,
                characterStart.y,
                characterWidth,
                editor.lineHeight,
            )
            val characterCenter = Point(
                characterBounds.x + characterBounds.width / 2,
                characterBounds.y + characterBounds.height / 2,
            )
            val screenLocation = componentToScreen(contentComponent, characterCenter)
            locationReference.set(screenLocation)
            val psiFile = PsiDocumentManager.getInstance(target.project)
                .getPsiFile(editor.document)
                ?: error("The selected editor document has no PSI file")
            val targetLeaf = psiFile.findElementAt(characterOffset)
            val targetRange = targetLeaf?.textRange
            val departureLocalPoint = targetRange
                ?.takeIf { characterOffset in it.startOffset until it.endOffset }
                ?.let { range ->
                    val tokenEnd = editor.offsetToXY(range.endOffset.coerceAtMost(documentLength))
                    if (tokenEnd.y == characterCenter.y - editor.lineHeight / 2) {
                        Point(tokenEnd.x + HOVER_EXIT_MARGIN_PIXELS, characterCenter.y)
                    } else {
                        null
                    }
                }
            val departureScreenPoint = departureLocalPoint?.let {
                componentToScreen(contentComponent, it)
            } ?: run {
                val ideWindow = SwingUtilities.getWindowAncestor(contentComponent)
                    ?: error("The selected editor is not attached to an IDE window")
                val windowLocation = ideWindow.locationOnScreen
                Point(windowLocation.x + ideWindow.width / 2, windowLocation.y + 5)
            }
            val contentLocation = contentComponent.locationOnScreen
            val manualScreenLocation = Point(
                contentLocation.x + characterCenter.x,
                contentLocation.y + characterCenter.y,
            )
            check(screenLocation == manualScreenLocation) {
                "Editor content-to-screen conversion disagrees: converted=$screenLocation; " +
                    "contentOrigin=$contentLocation; contentPoint=$characterCenter; manual=$manualScreenLocation"
            }
            val visibleArea = editor.scrollingModel.visibleArea
            val finalVisibleArea = editor.scrollingModel.visibleAreaOnScrollingFinished
            val contentBounds = Rectangle(0, 0, contentComponent.width, contentComponent.height)
            val targetVisible = contentBounds.contains(characterBounds) && visibleArea.contains(characterBounds)
            val scrollingFinished = visibleArea == finalVisibleArea
            val screenVisible = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
                .any { device -> device.defaultConfiguration.bounds.contains(screenLocation) }
            val transform = contentComponent.graphicsConfiguration.defaultTransform
            // 远程数组尾部依次传递字符矩形、当前可见区域、目标可见、滚动完成和桌面可见状态。
            geometryReference.set(
                intArrayOf(
                    characterCenter.x,
                    characterCenter.y,
                    contentLocation.x,
                    contentLocation.y,
                    manualScreenLocation.x,
                    manualScreenLocation.y,
                    (transform.scaleX * 1_000).toInt(),
                    (transform.scaleY * 1_000).toInt(),
                    characterBounds.x,
                    characterBounds.y,
                    characterBounds.width,
                    characterBounds.height,
                    visibleArea.x,
                    visibleArea.y,
                    visibleArea.width,
                    visibleArea.height,
                    if (targetVisible) 1 else 0,
                    if (scrollingFinished) 1 else 0,
                    if (screenVisible) 1 else 0,
                ),
            )

            departureReference.set(departureScreenPoint)
        }

        val location = checkNotNull(locationReference.get()) { "The selected editor caret location was not resolved" }
        val departure = checkNotNull(departureReference.get()) { "The editor gutter hover departure was not resolved" }
        val offsets = checkNotNull(offsetsReference.get()) { "The selected editor hover offsets were not resolved" }
        val geometry = checkNotNull(geometryReference.get()) { "The editor hover screen geometry was not resolved" }
        check(location != departure) { "The hover target overlaps the editor gutter" }
        return arrayOf(departure.x, departure.y, location.x, location.y, offsets[0], offsets[1], *geometry.toTypedArray())
    }

    /** 通过 IntelliJ 编辑器鼠标事件记录实际命中的 PSI，区分坐标命中与文档 target 竞争。 */
    fun beginSelectedEditorMouseEventTrace() {
        ApplicationManager.getApplication().invokeAndWait {
            check(activeEditorMouseTrace.get() == null) { "An editor mouse event trace is already active" }
            val trace = EditorMouseEventTrace(selectedEditorTarget())
            trace.target.editor.addEditorMouseMotionListener(trace.listener)
            activeEditorMouseTrace.set(trace)
        }
    }

    /** 移除编辑器鼠标监听并返回悬停期间逐项记录的 PSI 命中。 */
    fun endSelectedEditorMouseEventTrace(): Array<String> {
        val eventsReference = AtomicReference<List<String>>()
        ApplicationManager.getApplication().invokeAndWait {
            val trace = activeEditorMouseTrace.get()
                ?: error("No editor mouse event trace is active")
            trace.target.editor.removeEditorMouseMotionListener(trace.listener)
            check(activeEditorMouseTrace.compareAndSet(trace, null)) {
                "The active editor mouse event trace changed while it was being removed"
            }
            eventsReference.set(trace.events.toList())
        }
        return checkNotNull(eventsReference.get()) { "The editor mouse event trace was not returned" }.toTypedArray()
    }

    /** 返回主 IDEA 窗口中当前可见编辑器区域以外的安全点，供悬停之间离开编辑器 PSI。 */
    fun editorWindowSafePoint(): Array<Int> {
        val pointReference = AtomicReference<Point>()
        ApplicationManager.getApplication().invokeAndWait {
            val editor = selectedEditorTarget().editor
            val contentComponent = editor.contentComponent
            check(contentComponent.isShowing) { "The selected editor content component is not showing" }
            val visibleArea = editor.scrollingModel.visibleArea
            val visibleOrigin = componentToScreen(contentComponent, Point(visibleArea.x, visibleArea.y))
            val editorBounds = Rectangle(
                visibleOrigin.x,
                visibleOrigin.y,
                visibleArea.width,
                visibleArea.height,
            )
            val window = SwingUtilities.getWindowAncestor(contentComponent)
                ?: error("The selected editor is not attached to an IDE window")
            check(window.isShowing) { "The IDE main window is not showing" }
            val windowLocation = window.locationOnScreen
            val windowBounds = Rectangle(windowLocation.x, windowLocation.y, window.width, window.height)
            val candidates = listOf(
                Point(windowLocation.x + window.width / 2, windowLocation.y + 5),
                Point(editorBounds.x - 3, editorBounds.y + editorBounds.height / 2),
                Point(editorBounds.x + editorBounds.width / 2, editorBounds.y - 3),
            )
            val screenDevices = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
            val safePoint = candidates.firstOrNull { candidate ->
                windowBounds.contains(candidate) && !editorBounds.contains(candidate) &&
                    screenDevices.any { device -> device.defaultConfiguration.bounds.contains(candidate) }
            } ?: error("The IDE window has no visible mouse point outside the selected editor")
            pointReference.set(safePoint)
        }
        val point = checkNotNull(pointReference.get()) { "The IDE safe pointer point was not resolved" }
        return arrayOf(point.x, point.y)
    }

    /** 将真实系统鼠标坐标转换为所选编辑器的 PSI 偏移，供悬停操作核验目标。 */
    fun inspectPointerAtSelectedEditor(): Array<String> {
        val stateReference = AtomicReference<Array<String>>()
        ApplicationManager.getApplication().invokeAndWait {
            val target = selectedEditorTarget()
            val editor = target.editor
            val pointer = java.awt.MouseInfo.getPointerInfo()?.location
                ?: error("The desktop pointer location is unavailable")
            val localPoint = screenToComponent(editor.contentComponent, pointer)
            val visualPosition = editor.xyToVisualPosition(localPoint)
            val offset = editor.visualPositionToOffset(visualPosition).coerceIn(0, editor.document.textLength)
            val psiFile = PsiDocumentManager.getInstance(target.project).getPsiFile(editor.document)
            val leaf = psiFile?.findElementAt(offset.coerceAtMost((editor.document.textLength - 1).coerceAtLeast(0)))
            val leafRange = leaf?.textRange
            val virtualFile = FileDocumentManager.getInstance().getFile(editor.document)
            stateReference.set(
                arrayOf(
                    virtualFile?.path.orEmpty(),
                    pointer.x.toString(),
                    pointer.y.toString(),
                    localPoint.x.toString(),
                    localPoint.y.toString(),
                    offset.toString(),
                    leaf?.javaClass?.name.orEmpty(),
                    leaf?.text.orEmpty(),
                    leafRange?.startOffset?.toString().orEmpty(),
                    leafRange?.endOffset?.toString().orEmpty(),
                    editor.caretModel.offset.toString(),
                ),
            )
        }
        return checkNotNull(stateReference.get()) { "The editor pointer state was not resolved" }
    }

    /** 判断真实系统指针是否落在 selected editor 当前可见的文本区域内。 */
    fun isSystemPointerOverSelectedEditor(): Boolean {
        val stateReference = AtomicReference<Boolean>()
        ApplicationManager.getApplication().invokeAndWait {
            val editor = selectedEditorTarget().editor
            val component = editor.contentComponent
            check(component.isShowing) { "The selected editor content component is not showing" }
            val pointer = java.awt.MouseInfo.getPointerInfo()?.location
                ?: error("The desktop pointer location is unavailable")
            val localPoint = screenToComponent(component, pointer)
            stateReference.set(editor.scrollingModel.visibleArea.contains(localPoint))
        }
        return checkNotNull(stateReference.get()) { "The editor pointer containment state was not resolved" }
    }

    /** 读取所有可见文档弹窗，按“文本、HTML”成对返回，避免竞争弹窗的旧内容遮蔽当前结果。 */
    fun documentationPopupContents(): Array<String> {
        val contentsReference = AtomicReference<List<Array<String>>>()
        ApplicationManager.getApplication().invokeAndWait {
            contentsReference.set(documentationPopupPanes().mapNotNull(::readDocumentationPopupContent))
        }
        return checkNotNull(contentsReference.get()) { "The documentation popup contents were not resolved" }
            .flatMap { it.asList() }
            .toTypedArray()
    }

    /** 读取所有可见顶层窗口的控件文本和可见编辑器文档，供真实 UI 弹窗断言使用。 */
    fun visibleWindowContents(): Array<String> {
        val contentsReference = AtomicReference<List<String>>()
        ApplicationManager.getApplication().invokeAndWait {
            val visibleWindows = Window.getWindows().filter(Window::isShowing)
            val visibleEditorTexts = EditorFactory.getInstance().allEditors
                .filter { editor -> editor.component.isShowing }
                .groupBy { editor -> SwingUtilities.getWindowAncestor(editor.component) }

            contentsReference.set(visibleWindows.mapNotNull { window ->
                val componentTexts = descendants(window)
                    .filter(Component::isShowing)
                    .mapNotNull(::visibleComponentText)
                val editorTexts = visibleEditorTexts[window].orEmpty()
                    .mapNotNull { editor -> editor.document.text.takeIf(String::isNotBlank) }
                val title = when (window) {
                    is Frame -> window.title
                    is java.awt.Dialog -> window.title
                    else -> window.accessibleContext?.accessibleName.orEmpty()
                }
                val text = (listOfNotNull(title.takeIf(String::isNotBlank)) + componentTexts + editorTexts)
                    .distinct()
                    .joinToString("\n")
                    .trim()
                text.takeIf(String::isNotBlank)?.let { content ->
                    "window=${window.javaClass.name}; title=$title\n$content"
                }
            })
        }
        return checkNotNull(contentsReference.get()) { "The visible IDE window contents were not resolved" }
            .toTypedArray()
    }

    /** 按组件运行时类型读取可见子树文本，避免窗口内其它编辑器内容满足弹窗断言。 */
    fun visibleComponentContents(componentClassName: String): Array<String> {
        require(componentClassName.isNotBlank()) { "componentClassName must not be blank" }

        val contentsReference = AtomicReference<List<String>>()
        ApplicationManager.getApplication().invokeAndWait {
            val visibleEditors = EditorFactory.getInstance().allEditors
                .filter { editor -> editor.component.isShowing }
            val componentContents = Window.getWindows()
                .asSequence()
                .filter(Window::isShowing)
                .flatMap { window ->
                    descendants(window)
                        .filter { component ->
                            component.isShowing && component.javaClass.name == componentClassName
                        }
                        .map { component ->
                            val texts = descendants(component)
                                .filter(Component::isShowing)
                                .mapNotNull(::visibleComponentText)
                                .toMutableList()
                            visibleEditors
                                .filter { editor -> SwingUtilities.isDescendingFrom(editor.component, component) }
                                .mapNotNullTo(texts) { editor -> editor.document.text.takeIf(String::isNotBlank) }
                            "component=$componentClassName; window=${window.javaClass.name}\n" +
                                texts.distinct().joinToString("\n").trim()
                        }
                }
                .toList()
            contentsReference.set(componentContents)
        }
        return checkNotNull(contentsReference.get()) { "The visible component contents were not resolved" }
            .toTypedArray()
    }

    /** 兼容只需读取一个弹窗的调用方；内容断言使用 [documentationPopupContents]。 */
    fun documentationPopupContent(): Array<String>? = documentationPopupContents()
        .takeIf { it.size >= 2 }
        ?.take(2)
        ?.toTypedArray()

    private fun readDocumentationPopupContent(popup: Component): Array<String>? {
        val descendants = descendants(popup).toList()
        val html = descendants.filterIsInstance<JEditorPane>()
            .joinToString("\n") { it.text }
            .trim()
        val text = buildList {
            descendants.filterIsInstance<JTextComponent>().forEach { component ->
                val document = component.document
                if (document.length > 0) add(document.getText(0, document.length))
            }
            descendants.filterIsInstance<JLabel>()
                .mapNotNullTo(this) { it.text?.takeIf(String::isNotBlank) }
        }.distinct().joinToString("\n").trim()

        return arrayOf(text, html).takeIf { text.isNotBlank() || html.isNotBlank() }
    }

    private fun visibleComponentText(component: Component): String? = when (component) {
        is JTextComponent -> component.text?.takeIf(String::isNotBlank)
        is JLabel -> component.text?.takeIf(String::isNotBlank)
        is AbstractButton -> component.text?.takeIf(String::isNotBlank)
        else -> component.accessibleContext?.accessibleName?.takeIf(String::isNotBlank)
    }

    /** 查询当前 UI 中是否存在可见 DocumentationPopupPane。 */
    fun isDocumentationPopupVisible(): Boolean {
        val visibleReference = AtomicReference<Boolean>()
        ApplicationManager.getApplication().invokeAndWait {
            val project = currentProject()
            val managerVisible = project.getService(DocumentationManager::class.java).isPopupVisible
            visibleReference.set(managerVisible || documentationPopupPanes().isNotEmpty())
        }
        return checkNotNull(visibleReference.get()) { "The documentation popup state was not resolved" }
    }

    /** 记录文档管理器状态、可见 Swing 文档组件及 Windows 前台窗口元数据。 */
    fun documentationPopupDiagnostics(): Array<String> {
        val diagnosticsReference = AtomicReference<Array<String>>()
        ApplicationManager.getApplication().invokeAndWait {
            val project = currentProject()
            val managerVisible = project.getService(DocumentationManager::class.java).isPopupVisible
            val windows = Window.getWindows()
            val documentationComponents = windows.asSequence()
                .filter(Window::isShowing)
                .flatMap(::descendants)
                .filter(Component::isShowing)
                .filter { component ->
                    component.javaClass.name.startsWith("com.intellij.lang.documentation.ide") ||
                        component.javaClass.name.contains("DocumentationHintEditorPane")
                }
                .map { component ->
                    "${component.javaClass.name}[bounds=${component.bounds}, showing=${component.isShowing}]"
                }
                .take(30)
                .toList()
            val editorWindow = selectedEditorTarget().editor.contentComponent.let(SwingUtilities::getWindowAncestor)
            diagnosticsReference.set(
                arrayOf(
                    "documentationManagerPopupVisible=$managerVisible",
                    "documentationPanes=${documentationPopupPanes().map { pane ->
                        val owner = SwingUtilities.getWindowAncestor(pane)
                        val content = readDocumentationPopupContent(pane)?.joinToString(" / ").orEmpty()
                        "${pane.javaClass.name}[bounds=${owner?.bounds}, content=${content.take(500)}]"
                    }}",
                    "visibleWindows=${windows.filter(Window::isShowing).joinToString { window ->
                        "${window.javaClass.name}[bounds=${window.bounds}, active=${window.isActive}]"
                    }}",
                    "editorWindow=${editorWindow?.javaClass?.name}; awtActive=${editorWindow?.isActive}; " +
                        "iconified=${(editorWindow as? Frame)?.extendedState?.and(Frame.ICONIFIED) != 0}",
                    "documentationComponents=${documentationComponents.joinToString()}",
                ) + nativeWindowDiagnostics(editorWindow)
            )
        }
        return checkNotNull(diagnosticsReference.get()) { "The documentation popup diagnostics were not resolved" }
    }

    /** 返回 IDEA 当前 tooltip 延迟，并留出文档组件完成渲染的时间。 */
    fun quickDocumentationHoverDelayMillis(): Int {
        val tooltipDelay = Registry.intValue(QUICK_DOCUMENTATION_TOOLTIP_DELAY_REGISTRY_KEY)
        check(tooltipDelay >= 0) { "IDE returned a negative tooltip delay: $tooltipDelay" }
        return Math.addExact(tooltipDelay, QUICK_DOCUMENTATION_RENDER_SETTLE_DELAY_MILLIS)
    }

    /** 设置并返回当前 IDEA 的 mouseover Quick Documentation 开关状态。 */
    fun setQuickDocumentationOnMouseOver(enabled: Boolean): Boolean {
        val stateReference = AtomicReference<Boolean>()
        ApplicationManager.getApplication().invokeAndWait {
            val settings = EditorSettingsExternalizable.getInstance()
            settings.setShowQuickDocOnMouseOverElement(enabled)
            stateReference.set(settings.isShowQuickDocOnMouseOverElement)
        }
        return checkNotNull(stateReference.get()) { "The Quick Documentation mouseover setting was not resolved" }
    }

    /** 读取当前 IDEA 的 mouseover Quick Documentation 开关状态。 */
    fun isQuickDocumentationOnMouseOverEnabled(): Boolean {
        val stateReference = AtomicReference<Boolean>()
        ApplicationManager.getApplication().invokeAndWait {
            stateReference.set(EditorSettingsExternalizable.getInstance().isShowQuickDocOnMouseOverElement)
        }
        return checkNotNull(stateReference.get()) { "The Quick Documentation mouseover setting was not resolved" }
    }

    private fun documentationPopupPanes(): List<Component> = Window.getWindows()
        .asSequence()
        .filter(Window::isShowing)
        .flatMap(::descendants)
        .filter { it.isShowing && it.javaClass.name == DOCUMENTATION_POPUP_PANE_CLASS }
        .toList()

    private fun selectedEditorTarget(): EditorFocusTarget {
        val project = currentProject()
        val editor = FileEditorManager.getInstance(project).selectedTextEditor
            ?: error("The active project does not have a selected text editor")
        return EditorFocusTarget(project, editor)
    }

    /** 将编辑器局部坐标转换为 Robot 使用的 AWT 屏幕坐标。 */
    private fun componentToScreen(component: Component, point: Point): Point =
        Point(point).also { SwingUtilities.convertPointToScreen(it, component) }

    /** 将 MouseInfo 返回的 AWT 屏幕坐标转换为编辑器局部坐标。 */
    private fun screenToComponent(component: Component, point: Point): Point =
        Point(point).also { SwingUtilities.convertPointFromScreen(it, component) }

    private fun activateIdeWindow(editor: Editor): Point {
        val window = SwingUtilities.getWindowAncestor(editor.contentComponent)
            ?: error("The selected editor is not attached to an IDE window")
        check(window.isDisplayable) { "The selected editor window is not displayable" }
        restoreIdeWindow(window)
        val location = window.locationOnScreen
        return Point(location.x + window.width / 2, location.y + 5)
    }

    private fun restoreIdeWindow(window: Window) {
        if (window is Frame && window.extendedState and Frame.ICONIFIED != 0) {
            window.extendedState = window.extendedState and Frame.ICONIFIED.inv()
        }
        window.isVisible = true
        window.toFront()
        window.requestFocus()
        requestNativeForeground(window)
    }

    /** 区分组件树残留焦点与可接收真实桌面鼠标事件的前台窗口状态。 */
    private fun editorWindowFocusState(target: EditorFocusTarget): EditorWindowFocusState {
        val editor = target.editor
        val window = SwingUtilities.getWindowAncestor(editor.contentComponent)
            ?: error("The selected editor is not attached to an IDE window")
        val iconified = window is Frame && window.extendedState and Frame.ICONIFIED != 0
        val focusOwner = IdeFocusManager.getInstance(target.project).focusOwner
            ?: KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
        val editorFocused = focusOwner === editor.contentComponent ||
            focusOwner != null && SwingUtilities.isDescendingFrom(focusOwner, editor.contentComponent)
        val nativeForeground = nativeForegroundBelongsToIde(window)
        return EditorWindowFocusState(
            showing = window.isShowing,
            active = window.isActive,
            iconified = iconified,
            editorFocused = editorFocused,
            nativeForeground = nativeForeground,
        )
    }

    /** Windows AWT 的 isActive 不保证当前原生前台 HWND 属于被测 IDEA 进程。 */
    private fun nativeForegroundBelongsToIde(window: Window): Boolean? {
        if (!isWindows()) return null
        return runCatching {
            val foreground = User32.INSTANCE.GetForegroundWindow() ?: return@runCatching false
            val foregroundProcessId = IntByReference()
            User32.INSTANCE.GetWindowThreadProcessId(foreground, foregroundProcessId)
            val ideWindow = HWND(Native.getWindowPointer(window))
            val ideProcessId = IntByReference()
            User32.INSTANCE.GetWindowThreadProcessId(ideWindow, ideProcessId)
            foregroundProcessId.value == ideProcessId.value
        }.getOrElse { false }
    }

    /** 通过 Windows 原生窗口 API 还原并请求前台，再由 AWT Robot 完成实际点击激活。 */
    private fun requestNativeForeground(window: Window) {
        if (!isWindows()) return
        runCatching {
            val hwnd = HWND(Native.getWindowPointer(window))
            if (window is Frame && window.extendedState and Frame.ICONIFIED != 0) {
                User32.INSTANCE.ShowWindow(hwnd, WinUser.SW_RESTORE)
            }
            User32.INSTANCE.BringWindowToTop(hwnd)
            User32.INSTANCE.SetForegroundWindow(hwnd)
        }
    }

    /** 输出当前 IDE 窗口及原生前台窗口的 PID、类名与可见/最小化状态，不读取其他进程标题。 */
    private fun nativeWindowDiagnostics(window: Window?): Array<String> {
        if (!isWindows()) return arrayOf("nativeWindow=unsupported on ${System.getProperty("os.name")}")
        if (window == null) return arrayOf("nativeWindow=<IDE window unavailable>")
        return runCatching {
            val ideHwnd = HWND(Native.getWindowPointer(window))
            val foreground = User32.INSTANCE.GetForegroundWindow()
            val ideProcessId = IntByReference()
            User32.INSTANCE.GetWindowThreadProcessId(ideHwnd, ideProcessId)
            val foregroundProcessId = IntByReference()
            if (foreground != null) User32.INSTANCE.GetWindowThreadProcessId(foreground, foregroundProcessId)
            arrayOf(
                "nativeIdeWindow=${windowMetadata(ideHwnd, ideProcessId.value, foreground == ideHwnd)}",
                "nativeForeground=${foreground?.let { windowMetadata(it, foregroundProcessId.value, true) } ?: "<none>"}",
                "nativeCurrentProcessId=${Kernel32.INSTANCE.GetCurrentProcessId()}",
            )
        }.getOrElse { arrayOf("nativeWindowDiagnosticsError=${it.javaClass.name}: ${it.message}") }
    }

    private fun windowMetadata(hwnd: HWND, processId: Int, foreground: Boolean): String {
        val className = CharArray(256)
        User32.INSTANCE.GetClassName(hwnd, className, className.size)
        val placement = WinUser.WINDOWPLACEMENT().apply { length = size() }
        val placementAvailable = User32.INSTANCE.GetWindowPlacement(hwnd, placement).booleanValue()
        val minimized = placementAvailable && placement.showCmd in setOf(2, 6, 7, 11)
        return "hwnd=${hwnd.pointer}; pid=$processId; class=${className.concatToString().trimEnd('\u0000')}; " +
            "visible=${User32.INSTANCE.IsWindowVisible(hwnd)}; iconic=$minimized; " +
            "foreground=$foreground"
    }

    private fun isWindows(): Boolean = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)

    private fun currentProject(): Project {
        val dataContext = DataManager.getInstance().dataContext
        val focusedProject = CommonDataKeys.PROJECT.getData(dataContext)
            ?.takeUnless(Project::isDisposed)
        if (focusedProject != null) return focusedProject

        val openProjects = ProjectManager.getInstance().openProjects.filterNot(Project::isDisposed)
        return openProjects.singleOrNull()
            ?: error("Expected one active IDE project, found ${openProjects.size}")
    }

    private fun descendants(component: Component): Sequence<Component> = sequence {
        yield(component)
        if (component is java.awt.Container) {
            component.components.forEach { child -> yieldAll(descendants(child)) }
        }
    }

    private companion object {
        val UI_TEST_HOOK_EP: ExtensionPointName<UiTestHook> =
            ExtensionPointName.create("org.cangnova.cangjie.test.ui.hooks")
        const val DOCUMENTATION_POPUP_PANE_CLASS = "com.intellij.lang.documentation.ide.ui.DocumentationPopupPane"
        const val MAX_EDITOR_MOUSE_TRACE_EVENTS = 128
        const val FOCUS_POLL_INTERVAL_MILLIS = 25L
        const val FOCUS_ACTIVATION_RETRY_DELAY_MILLIS = 100
        const val HOVER_EXIT_MARGIN_PIXELS = 4
        const val QUICK_DOCUMENTATION_TOOLTIP_DELAY_REGISTRY_KEY = "ide.tooltip.initialDelay"
        const val QUICK_DOCUMENTATION_RENDER_SETTLE_DELAY_MILLIS = 250
    }

    private data class EditorFocusTarget(val project: Project, val editor: Editor)

    private class EditorMouseEventTrace(val target: EditorFocusTarget) {
        val events = CopyOnWriteArrayList<String>()
        val listener = object : EditorMouseMotionListener {
            override fun mouseMoved(event: EditorMouseEvent) {
                val mouseEvent = event.mouseEvent
                if (mouseEvent.id != MouseEvent.MOUSE_MOVED) return
                val editor = target.editor
                val offset = event.offset.coerceIn(0, (editor.document.textLength - 1).coerceAtLeast(0))
                val description = runCatching {
                    ReadAction.compute<String, RuntimeException> {
                        val psiFile = PsiDocumentManager.getInstance(target.project).getPsiFile(editor.document)
                        val leaf = psiFile?.findElementAt(offset)
                        val call = leaf?.let {
                            PsiTreeUtil.getParentOfType(it, org.cangnova.cangjie.psi.CjCallExpression::class.java, false)
                        }
                        "when=${mouseEvent.`when`}; source=${mouseEvent.component.javaClass.simpleName}; " +
                            "offset=${event.offset}; overText=${event.isOverText}; " +
                            "leaf=${leaf?.javaClass?.simpleName}; leafStart=${leaf?.textRange?.startOffset}; " +
                            "leafEnd=${leaf?.textRange?.endOffset}; leafText=${leaf?.text?.take(48)}; " +
                            "call=${call?.text?.take(80)}"
                    }
                }.getOrElse {
                    "when=${mouseEvent.`when`}; source=${mouseEvent.component.javaClass.simpleName}; " +
                        "offset=${event.offset}; overText=${event.isOverText}; " +
                        "eventReadError=${it.javaClass.simpleName}:${it.message}"
                }
                if (events.size < MAX_EDITOR_MOUSE_TRACE_EVENTS) events += description
            }
        }
    }

    private data class DocumentationDiagnosticsContext(
        val project: Project,
        val editor: Editor,
        val psiFile: com.intellij.psi.PsiFile,
        val caretOffset: Int,
        val filePath: String,
        val psiAncestry: String,
    )

    private data class EditorWindowFocusState(
        val showing: Boolean,
        val active: Boolean,
        val iconified: Boolean,
        val editorFocused: Boolean,
        val nativeForeground: Boolean?,
    ) {
        val isWindowActive: Boolean
            get() = showing && active && !iconified && nativeForeground != false

        val isReady: Boolean
            get() = isWindowActive && editorFocused
    }
}
