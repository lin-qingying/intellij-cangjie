package org.cangnova.cangjie.ide.toolwindow.cfirtrace

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Font
import java.io.File
import java.nio.file.Path
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTabbedPane
import javax.swing.JTextArea
import javax.swing.JTree
import javax.swing.event.TreeSelectionEvent
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

/**
 * 轨迹浏览界面：左侧是运行/请求事件层级，右侧可切换 CFIR 树、文本、阶段差异和依赖链。
 */
internal class CfirTraceToolWindowPanel(private val project: Project) : JPanel(BorderLayout()) {
    private val captureService = project.getService(CfirTraceCaptureService::class.java)

    private val statusLabel = JLabel("选择一个仓颉源文件并显式运行分析，或打开已有 `.cjtrace`。")
    private val recordButton = JButton()
    private val eventTree = Tree(DefaultTreeModel(DefaultMutableTreeNode("尚未加载轨迹")))
    private val cfirTree = Tree(DefaultTreeModel(DefaultMutableTreeNode("选择一个阶段事件")))
    private val graphPanel = CfirTraceGraphPanel()
    private val renderedText = createReadOnlyTextArea()
    private val diffText = createReadOnlyTextArea()
    private val dependencyText = createReadOnlyTextArea()
    private val diagnosticText = createReadOnlyTextArea()
    private var artifact: CfirTraceArtifact? = null
    private var loadedPath: String? = null
    private var selectedTarget: CfirTraceTarget? = null

    init {
        border = JBUI.Borders.empty(6)
        add(createToolbar(), BorderLayout.NORTH)
        add(createMainContent(), BorderLayout.CENTER)
        add(statusLabel, BorderLayout.SOUTH)
        eventTree.addTreeSelectionListener(::onEventSelected)
        cfirTree.addTreeSelectionListener(::onCfirNodeSelected)
        graphPanel.onNodeSelected = { selectedTarget = it.target }
        refreshCaptureState()
    }

    private fun createToolbar(): JComponent {
        val toolbar = JPanel(BorderLayout(JBUI.scale(6), 0))
        val actions = JPanel()
        recordButton.addActionListener { captureSelectedFile() }
        actions.add(recordButton)
        actions.add(JButton("转到源码").apply { addActionListener { navigateToSelectedSource() } })
        actions.add(JButton("打开轨迹…").apply { addActionListener { chooseTraceFile() } })
        actions.add(JButton("刷新").apply { addActionListener { refreshCaptureState() } })
        toolbar.add(actions, BorderLayout.WEST)
        return toolbar
    }

    private fun createMainContent(): JComponent {
        val left = JPanel(BorderLayout())
        left.add(JLabel("运行 / Analysis 请求"), BorderLayout.NORTH)
        left.add(JScrollPane(eventTree), BorderLayout.CENTER)
        left.preferredSize = Dimension(JBUI.scale(340), JBUI.scale(500))

        val tabs = JTabbedPane()
        tabs.addTab("CFIR 树", JScrollPane(cfirTree))
        tabs.addTab("CFIR 关系图", JScrollPane(graphPanel))
        tabs.addTab("CFIR 文本", JScrollPane(renderedText))
        tabs.addTab("阶段差异", JScrollPane(diffText))
        tabs.addTab("依赖链", JScrollPane(dependencyText))
        tabs.addTab("诊断", JScrollPane(diagnosticText))

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, tabs).apply {
            resizeWeight = 0.30
            dividerLocation = JBUI.scale(340)
        }
        return split
    }

    private fun captureSelectedFile() {
        val virtualFile = FileEditorManager.getInstance(project).selectedFiles.firstOrNull()
        if (virtualFile == null) {
            statusLabel.text = "请先打开一个仓颉源文件。"
            return
        }
        val accepted = captureService.capture(virtualFile) { result ->
            result.fold(
                onSuccess = { path ->
                    statusLabel.text = "阶段采集完成，打开工件：$path"
                    loadTrace(path)
                },
                onFailure = { failure ->
                    statusLabel.text = "阶段采集失败：${failure.message ?: failure.javaClass.simpleName}"
                },
            )
            refreshCaptureState()
        }
        statusLabel.text = if (accepted) "正在单独分析 ${virtualFile.name} 并采集 CFIR 阶段…" else "已有采集任务正在运行。"
        refreshCaptureState()
    }

    private fun chooseTraceFile() {
        val descriptor = FileChooserDescriptor(true, false, false, false, false, false)
            .withTitle("打开 CFIR 轨迹")
            .withDescription("选择本地 .cjtrace 文件")
        val file = FileChooserFactory.getInstance()
            .createFileChooser(descriptor, project, this)
            .choose(project, project.baseDir)
            .firstOrNull()
            ?: return
        loadTrace(Path.of(file.path))
    }

    private fun refreshCaptureState() {
        recordButton.isEnabled = !captureService.isCapturing
        recordButton.text = if (captureService.isCapturing) "正在采集…" else "分析当前文件"
    }

    private fun loadTrace(path: Path) {
        statusLabel.text = "正在加载轨迹：$path"
        com.intellij.util.concurrency.AppExecutorUtil.getAppExecutorService().execute {
            val normalizedPath = path.toAbsolutePath().normalize().toString()
            val result = try {
                Result.success(CfirTraceJsonCodec.read(path))
            } catch (failure: Exception) {
                Result.failure(failure)
            }
            javax.swing.SwingUtilities.invokeLater {
                if (project.isDisposed) return@invokeLater
                result.fold(
                    onSuccess = { loaded ->
                        artifact = loaded
                        loadedPath = normalizedPath
                        showEvents(loaded)
                        statusLabel.text = "已加载 ${loaded.events.size} 个事件、${loaded.snapshots.size} 个快照：$loadedPath"
                        if (loaded.truncationReason != null) {
                            statusLabel.text = "${statusLabel.text}（采集截断：${loaded.truncationReason}）"
                        }
                    },
                    onFailure = { failure ->
                        statusLabel.text = "无法打开轨迹：${failure.message ?: failure.javaClass.simpleName}"
                        artifact = null
                        loadedPath = null
                        eventTree.model = DefaultTreeModel(DefaultMutableTreeNode("轨迹加载失败"))
                        clearSnapshotViews()
                    },
                )
            }
        }
    }

    private fun showEvents(trace: CfirTraceArtifact) {
        val root = DefaultMutableTreeNode("${trace.traceId} · ${trace.events.size} events")
        val treeNodes = trace.events.associate { event ->
            event.id to DefaultMutableTreeNode(EventLabel(event))
        }
        trace.events.sortedBy(CfirTraceEvent::sequence).forEach { event ->
            val node = treeNodes.getValue(event.id)
            val parent = event.parentId?.let(treeNodes::get)
            (parent ?: root).add(node)
        }
        eventTree.model = DefaultTreeModel(root)
        for (row in 0 until minOf(eventTree.rowCount, 8)) eventTree.expandRow(row)
        if (trace.snapshots.isNotEmpty()) {
            val firstSnapshot = trace.snapshots.last()
            selectEvent(firstSnapshot.eventId)
        } else {
            clearSnapshotViews()
        }
    }

    private fun onEventSelected(event: TreeSelectionEvent) {
        val selected = eventTree.lastSelectedPathComponent as? DefaultMutableTreeNode ?: return
        val event = (selected.userObject as? EventLabel)?.event ?: return
        showEvent(event)
    }

    private fun showEvent(event: CfirTraceEvent) {
        val trace = artifact ?: return
        selectedTarget = event.target
        val snapshotIndex = trace.snapshots.indexOfLast { it.eventId == event.id }
        if (snapshotIndex >= 0) {
            showSnapshot(trace, snapshotIndex)
        } else {
            clearSnapshotViews()
            renderedText.text = "该事件没有采集 CFIR 快照。"
        }
        dependencyText.text = trace.dependencies
            .filter { it.triggeredByEventId == event.id || it.sourceTargetId == event.target?.stableId }
            .joinToString(System.lineSeparator(), transform = ::renderDependency)
            .ifBlank { "该事件没有记录声明依赖边。" }
        val eventTarget = event.target
        val diagnostics = trace.diagnostics
            .filter { diagnostic ->
                diagnostic.eventId == event.id ||
                    (eventTarget?.filePath != null && diagnostic.target?.filePath == eventTarget.filePath)
            }
        diagnosticText.text = diagnostics
            .joinToString(System.lineSeparator(), transform = ::renderDiagnostic)
            .ifBlank { "No diagnostics were recorded for this event." }
        diagnostics.firstOrNull()?.target?.let { selectedTarget = it }
        statusLabel.text = buildString {
            append(event.name)
            event.phase?.let { append(" · phase ").append(it) }
            append(" · ").append(event.outcome)
            append(" · ").append(event.elapsedNanos / 1_000_000.0).append(" ms")
            event.target?.filePath?.let { append(" · ").append(it) }
        }
    }

    private fun showSnapshot(trace: CfirTraceArtifact, index: Int) {
        val snapshot = trace.snapshots[index]
        selectedTarget = snapshot.target
        cfirTree.model = createCfirTree(snapshot)
        expandTree(cfirTree, maxDepth = 3)
        graphPanel.showSnapshot(snapshot)
        renderedText.text = snapshot.renderedText
        renderedText.caretPosition = 0
        diffText.text = buildDiff(trace, index)
        diffText.caretPosition = 0
    }

    private fun createCfirTree(snapshot: CfirTraceSnapshot): DefaultTreeModel {
        val root = DefaultMutableTreeNode("${snapshot.phase} · ${snapshot.target.stableId}")
        val treeNodes = snapshot.nodes.associate { node -> node.id to DefaultMutableTreeNode(NodeLabel(node)) }
        snapshot.nodes.forEach { node ->
            val treeNode = treeNodes.getValue(node.id)
            val parent = node.parentId?.let(treeNodes::get)
            (parent ?: root).add(treeNode)
        }
        return DefaultTreeModel(root)
    }

    private fun buildDiff(trace: CfirTraceArtifact, currentIndex: Int): String {
        val current = trace.snapshots[currentIndex]
        val previousIndex = (currentIndex - 1 downTo 0).firstOrNull { index ->
            trace.snapshots[index].target.stableId == current.target.stableId
        } ?: return "该目标没有更早的阶段快照。"
        val previous = trace.snapshots[previousIndex]
        val oldById = previous.nodes.associateBy(CfirTraceNode::id)
        val newById = current.nodes.associateBy(CfirTraceNode::id)
        val changes = buildList {
            current.nodes.forEach { node ->
                val old = oldById[node.id]
                when {
                    old == null -> add("+ ${node.kind} ${node.id}")
                    old != node -> add("~ ${node.kind} ${node.id}\n  before: $old\n  after:  $node")
                }
            }
            previous.nodes.filter { it.id !in newById }.forEach { node ->
                add("- ${node.kind} ${node.id}")
            }
            val oldLines = previous.renderedText.lineSequence().toList()
            val newLines = current.renderedText.lineSequence().toList()
            val newLineSet = newLines.toSet()
            val oldLineSet = oldLines.toSet()
            oldLines.filterNot(newLineSet::contains).forEach { add("- CFIR text: $it") }
            newLines.filterNot(oldLineSet::contains).forEach { add("+ CFIR text: $it") }
        }
        return buildString {
            appendLine("${previous.phase} → ${current.phase}")
            appendLine("${changes.size} changed nodes")
            if (changes.isEmpty()) appendLine("结构和语义字段没有变化。")
            else changes.forEach { appendLine(it) }
        }
    }

    private fun onCfirNodeSelected(event: TreeSelectionEvent) {
        val selected = cfirTree.lastSelectedPathComponent as? DefaultMutableTreeNode ?: return
        selectedTarget = (selected.userObject as? NodeLabel)?.node?.target
    }

    private fun clearSnapshotViews() {
        cfirTree.model = DefaultTreeModel(DefaultMutableTreeNode("Select a resolve phase event"))
        graphPanel.showSnapshot(null)
        renderedText.text = ""
        diffText.text = ""
        dependencyText.text = ""
        diagnosticText.text = ""
        selectedTarget = null
    }

    private fun selectEvent(eventId: Long) {
        val root = eventTree.model.root as? DefaultMutableTreeNode ?: return
        val path = findEventPath(root, eventId) ?: return
        eventTree.selectionPath = path
        eventTree.scrollPathToVisible(path)
    }

    private fun findEventPath(root: DefaultMutableTreeNode, eventId: Long): TreePath? {
        val path = ArrayList<Any>()
        fun visit(node: DefaultMutableTreeNode): Boolean {
            path += node
            if ((node.userObject as? EventLabel)?.event?.id == eventId) return true
            val children = node.children()
            while (children.hasMoreElements()) {
                if (visit(children.nextElement() as DefaultMutableTreeNode)) return true
            }
            path.removeAt(path.lastIndex)
            return false
        }
        return if (visit(root)) TreePath(path.toTypedArray()) else null
    }

    private fun expandTree(tree: JTree, maxDepth: Int) {
        for (row in 0 until tree.rowCount) {
            val path = tree.getPathForRow(row) ?: continue
            if (path.pathCount <= maxDepth) tree.expandPath(path)
        }
    }

    private fun renderDependency(dependency: CfirTraceDependency): String =
        "${dependency.sourceTargetId} → ${dependency.targetTargetId}" +
            (dependency.reason?.let { " ($it)" } ?: "")

    private fun renderDiagnostic(diagnostic: CfirTraceDiagnostic): String = buildString {
        append('[').append(diagnostic.severity).append("] ")
        append(diagnostic.factoryName).append(": ").append(diagnostic.message)
        diagnostic.target?.let { target ->
            target.filePath?.let { append("\n  ").append(it) }
            if (target.startOffset != null && target.endOffset != null) {
                append(":").append(target.startOffset).append("..").append(target.endOffset)
            }
        }
    }

    private fun navigateToSelectedSource() {
        val target = selectedTarget ?: return
        val path = target.filePath ?: return
        val file = LocalFileSystem.getInstance().findFileByPath(path) ?: return
        OpenFileDescriptor(project, file, target.startOffset ?: 0).navigate(true)
    }

    private fun createReadOnlyTextArea(): JTextArea = JTextArea().apply {
        isEditable = false
        lineWrap = false
        font = Font(Font.MONOSPACED, Font.PLAIN, 12)
    }

    private data class EventLabel(val event: CfirTraceEvent) {
        override fun toString(): String {
            val status = when (event.outcome) {
                CfirTraceOutcome.SUCCEEDED -> "✓"
                CfirTraceOutcome.FAILED -> "✕"
                CfirTraceOutcome.CANCELLED -> "○"
            }
            val elapsedMs = event.elapsedNanos / 1_000_000.0
            return "$status ${event.name} · ${"%.2f".format(elapsedMs)} ms"
        }
    }

    private data class NodeLabel(val node: CfirTraceNode) {
        override fun toString(): String =
            node.resolveState?.let { "${node.label} · $it" } ?: node.label
    }

    override fun removeNotify() {
        super.removeNotify()
    }

    override fun addNotify() {
        super.addNotify()
        refreshCaptureState()
    }
}
