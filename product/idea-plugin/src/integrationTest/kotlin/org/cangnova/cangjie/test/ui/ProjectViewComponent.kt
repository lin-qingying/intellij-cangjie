package org.cangnova.cangjie.test.ui

import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.sdk.ui.components.common.ideFrame
import com.intellij.driver.sdk.ui.components.common.toolwindows.projectView
import com.intellij.driver.sdk.ui.components.elements.JTreeComponent
import java.nio.file.Path
import java.time.Duration

/** 通过项目树选择和 IDEA 的导航 Action 打开文件，路径相对于项目根目录。 */
class ProjectViewComponent internal constructor(private val session: IdeTestSession) {
    fun openFile(relativePath: String, displayPath: List<String>? = null): Unit = session.withRemoteContext {
        val path = Path.of(relativePath)
        require(!path.isAbsolute && path.none { it.toString() == ".." }) { "Use a project-relative file path" }
        session.waits.projectOpened()
        DriverPlatformFocusAdapter.activateWindow(session)
        val frame = session.ui.robot.ideFrame()
        val projectButton = frame.leftToolWindowToolbar.projectButton
        session.waits.until("project toolbar is ready", Duration.ofSeconds(30)) {
            projectButton.present() && projectButton.component.isShowing()
        }
        if (!projectButton.isToolWindowVisible()) projectButton.click()
        session.waits.until("project tree becomes visible", Duration.ofSeconds(30)) {
            frame.xx { byType("com.intellij.ide.projectView.impl.ProjectViewTree") }.list()
                .any { it.component.isShowing() }
        }
        val projectName = checkNotNull(frame.project).getName()
        val tree = frame.projectView().projectViewTree
        tree.waitForNodesLoaded()
        var roots = emptyList<String>()
        var root: String? = null
        try {
            session.waits.until("project content root for $projectName", Duration.ofSeconds(30)) {
                roots = tree.collectExpandedPaths().filter { it.path.size == 1 }.map { it.path.single() }
                val matchingRoots = roots.filter { it.startsWith(projectName) }
                check(matchingRoots.size <= 1) { "Ambiguous project roots for $projectName: $roots" }
                root = matchingRoots.singleOrNull()
                root != null
            }
        } catch (failure: AssertionError) {
            throw AssertionError("Project content root did not become visible for $projectName; roots=$roots", failure)
        }
        // Java 等语言的文件节点可能显示主声明名称；调用方可明确给出 UI 路径。
        val displayed = displayPath ?: path.map { it.toString() }
        require(displayed.isNotEmpty() && displayed.all(String::isNotBlank))
        val target = listOf(checkNotNull(root)) + displayed
        tree.expandPath(*target.dropLast(1).toTypedArray())
        DriverPlatformFocusAdapter.activateWindow(session)
        val row = checkNotNull(tree.findExpandedPath(*target.toTypedArray(), fullMatch = true)) {
            "Project tree row not found for $target"
        }
        // 对位 Driver JTreeUiComponent.selectRows 的 EDT 选择，使用完整路径解析出的行号。
        withContext(OnDispatcher.EDT) {
            cast(tree.component, JTreeComponent::class).setSelectionRows(intArrayOf(row.row))
        }
        fun selectedPaths(): List<List<String>> = tree.collectSelectedPaths().map { it.path }
        var lastEditorPath: String? = null
        fun targetEditorIsOpen(): Boolean {
            lastEditorPath = session.editor.stateOrNull()?.filePath
            return lastEditorPath?.let { Path.of(it).endsWith(path) } == true
        }
        try {
            session.waits.until("project tree selects $relativePath", Duration.ofSeconds(10)) {
                selectedPaths().singleOrNull()?.let { selected ->
                    // Driver 的选中路径包含 JTree 隐藏的项目根，展开行路径从可见节点开始。
                    val visiblePath = if (selected.size == target.size + 1 && selected.first() == projectName) {
                        selected.drop(1)
                    } else selected
                    visiblePath.size == target.size && visiblePath.zip(target).all { (actual, expected) ->
                        actual.equals(expected, ignoreCase = true)
                    }
                } == true
            }
            if (!targetEditorIsOpen()) session.actions.invoke("EditSource", tree)
            session.waits.until("editor opens $relativePath", Duration.ofSeconds(20), ::targetEditorIsOpen)
        } catch (failure: AssertionError) {
            // 可见树节点不足以证明打开动作生效。保留实际选择、窗口状态和编辑器文件作为失败证据。
            val state = runCatching {
                "selected=${selectedPaths()}, focused=${frame.isFocused()}, minimized=${frame.isMinimized()}"
            }.getOrElse {
                if (it !== failure) failure.addSuppressed(it)
                "tree state unavailable"
            }
            throw AssertionError("Project tree did not open $relativePath; editor=$lastEditorPath, $state", failure)
        }
    }
}
