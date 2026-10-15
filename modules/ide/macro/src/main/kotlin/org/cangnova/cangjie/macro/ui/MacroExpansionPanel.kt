/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * The use of this source code is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.macro.ui

import com.intellij.diff.DiffManager
import com.intellij.diff.DiffContentFactory
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorSettings
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.macro.service.MacroExpansionContribution
import org.cangnova.cangjie.macro.service.MacroExpansionResult
import org.cangnova.cangjie.macro.service.MacroExpansionSource
import org.cangnova.cangjie.macro.service.MacroLineAnchor
import org.cangnova.cangjie.macro.service.MacroSourcePosition
import org.cangnova.cangjie.macro.service.MacroSourceSnapshotValidity
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.psi.CjPsiFactory
import org.cangnova.cangjie.psi.elementContext
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.lang.CangJieFileType
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.FlowLayout
import java.awt.datatransfer.StringSelection
import java.io.IOException
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTextArea

/** Popup 关闭后释放编辑器与源文档监听器，避免预览窗口泄漏宿主资源。 */
internal fun JBPopup.disposeExpansionPanelOnClose(dispose: () -> Unit) {
    addListener(object : JBPopupListener {
        override fun onClosed(event: LightweightWindowEvent) {
            dispose()
        }
    })
}

/**
 * 宏展开结果面板
 *
 * 显示单个宏表达式的展开结果，包含语法高亮。
 *
 * ## 展开块 → 调用点（规格 §3 #14）
 *
 * 展开文本的每一行都带源位置锚点（来自 `.macrocall` 的行号前缀，见
 * [org.cangnova.cangjie.macro.service.MacroLineAnchor]）：**Ctrl/Cmd + 单击**任意一行，
 * 即可跳到它在源文件中的对应位置。这是「展开块 → 调用点」的正向映射，
 * 也是排查「这行代码到底是哪儿生成的」唯一可靠的手段。
 */
class MacroExpansionPanel(
    private val project: Project,
    private val result: MacroExpansionResult,
    private val diagnosticOffset: Int? = null,
    private val diagnosticLength: Int? = null,
    private val sourceContext: PsiElement? = null,
) : JPanel(BorderLayout()) {

    private val editor: EditorEx
    private val contributionPath = mutableListOf<MacroExpansionDrilldownView>()
    private val headerPanel = JPanel(BorderLayout())
    private val expansionVirtualFile: LightVirtualFile by lazy(::createExpansionVirtualFile)

    private val currentContributionView: MacroExpansionDrilldownView
        get() = contributionPath.last()

    /** 展开文本 → 源文件定位；源文件不可得时为 null（面板退化为纯查看）。 */
    private val sourceNavigator: MacroSourceNavigator? = MacroSourceNavigator.forResult(project, result, sourceContext)
    private val staleIndicator = MacroExpansionStaleIndicator(
        project,
        result.filePath,
        result.sourceDocumentModificationStamp,
    )

    init {
        contributionPath += MacroExpansionDrilldownView.from(result)

        // 创建编辑器显示展开后的代码
        val document = EditorFactory.getInstance().createDocument(currentContributionView.text)
        editor = EditorFactory.getInstance().createEditor(document, project) as EditorEx

        // 配置编辑器
        configureEditor(editor)

        // 设置语法高亮
        setupHighlighting(editor)

        renderCurrentContributionView()

        // 锚点跳转（Ctrl/Cmd + 单击）
        installAnchorNavigation(editor)

        // 构建布局
        add(headerPanel, BorderLayout.NORTH)
        add(editor.component, BorderLayout.CENTER)

        // 预览文本较短时缩小窗口；较长展开仍在有上限的编辑器区域中滚动查看。
        val editorHeight = (currentContributionView.text.lineSequence().count() * 18 + 60).coerceIn(140, 520)
        preferredSize = Dimension(JBUI.scale(820), JBUI.scale((editorHeight + 150).coerceAtMost(720)))
        border = JBUI.Borders.empty(5)
    }

    /**
     * 配置编辑器设置
     */
    private fun configureEditor(editor: EditorEx) {
        val settings: EditorSettings = editor.settings
        settings.isLineNumbersShown = true
        settings.isWhitespacesShown = false
        settings.isLineMarkerAreaShown = false
        settings.isIndentGuidesShown = true
        settings.isFoldingOutlineShown = true
        settings.additionalColumnsCount = 3
        settings.additionalLinesCount = 3
        settings.isCaretRowShown = true

        // 设置为只读
        editor.isViewer = true

        // 设置颜色方案
        editor.colorsScheme = EditorColorsManager.getInstance().globalScheme
    }

    /**
     * 设置语法高亮
     */
    private fun setupHighlighting(editor: EditorEx) {
        val fileType = FileTypeManager.getInstance().getFileTypeByExtension("cj")
        val highlighter = EditorHighlighterFactory.getInstance().createEditorHighlighter(
            project,
            fileType
        )
        editor.highlighter = highlighter
    }

    /** 使用 `.macrocall` 的逐行 source anchor，把当前调用范围对应的展开片段标出来。 */
    private fun highlightExpansionLinesFromCallSite() {
        if (staleIndicator.isStale) return
        val navigator = sourceNavigator ?: return
        val lines = navigator.expandedLinesMappedToCallSite(result, currentContributionView.lineAnchors)
        if (lines.isEmpty()) return

        val background = editor.colorsScheme.getColor(EditorColors.SELECTION_BACKGROUND_COLOR) ?: return
        val attributes = TextAttributes().apply { backgroundColor = background }
        for (line in lines) {
            if (line in 0 until editor.document.lineCount) {
                editor.markupModel.addLineHighlighter(line, HighlighterLayer.SELECTION, attributes)
            }
        }
    }

    /** 对递归展开的代码片段按生成它的宏层级着色。 */
    private fun highlightMacroContributions() {
        val contributions = sourceContributions()
        contributions.sortedBy { it.expansionDepth }.forEach { contribution ->
            val start = contribution.textRange.startOffset
            val end = contribution.textRange.endOffset
            if (start < end && end <= editor.document.textLength) {
                val attributes = TextAttributes().apply {
                    backgroundColor = contributionColor(contribution.expansionDepth)
                }
                editor.markupModel.addRangeHighlighter(
                    start,
                    end,
                    HighlighterLayer.ADDITIONAL_SYNTAX,
                    attributes,
                    HighlighterTargetArea.EXACT_RANGE,
                )
            }
        }
    }

    /** 图例把颜色对应到宏名与展开层级，便于识别每个生成片段的来源。 */
    private fun createContributionLegend(): JPanel? {
        val items = sourceContributions()
            .distinctBy { it.expansionDepth to it.macroName }
            .sortedWith(compareBy<MacroExpansionContribution>({ it.expansionDepth }, { it.macroName }))
        val nestedContributions = currentContributionView.nestedContributions
        if (items.isEmpty() && nestedContributions.isEmpty()) return null

        return JPanel().apply {
            layout = javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS)
            if (items.isNotEmpty()) {
                add(JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
                    items.forEach { contribution ->
                        add(JBLabel(
                            CangJieMacroBundle.message(
                                "macro.expansion.panel.contribution",
                                contribution.macroName,
                                contribution.expansionDepth + 1,
                            )
                        ).apply {
                            isOpaque = true
                            background = contributionColor(contribution.expansionDepth)
                            border = BorderFactory.createCompoundBorder(
                                BorderFactory.createLineBorder(JBColor.GRAY),
                                BorderFactory.createEmptyBorder(1, 4, 1, 4),
                            )
                        })
                    }
                })
            }
            if (nestedContributions.isNotEmpty()) {
                add(JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
                    add(JBLabel(CangJieMacroBundle.message("macro.expansion.panel.contribution.drilldown.label")))
                    nestedContributions.forEachIndexed { index, contribution ->
                        add(JButton(
                            CangJieMacroBundle.message(
                                "macro.expansion.panel.contribution.drilldown.item",
                                contribution.macroName,
                                index + 1,
                            )
                        ).apply {
                            toolTipText = CangJieMacroBundle.message(
                                "macro.expansion.panel.contribution.drilldown.tooltip",
                                contribution.macroName,
                            )
                            addActionListener { enterNestedContribution(contribution) }
                        })
                    }
                })
            }
        }
    }

    private fun sourceContributions(): List<MacroExpansionContribution> = currentContributionView.contributions

    /** 将预览切到指定嵌套片段，并继续使用该片段自己的层级与源锚点。 */
    private fun enterNestedContribution(contribution: MacroExpansionContribution) {
        contributionPath += currentContributionView.enter(contribution)
        renderCurrentContributionView()
    }

    /** 返回面包屑中选择的层级。 */
    private fun showContributionPath(index: Int) {
        while (contributionPath.lastIndex > index) {
            contributionPath.removeAt(contributionPath.lastIndex)
        }
        renderCurrentContributionView()
    }

    /** 刷新文本、来源着色、锚点和面包屑。 */
    private fun renderCurrentContributionView() {
        ApplicationManager.getApplication().runWriteAction {
            editor.document.setText(currentContributionView.text)
        }
        editor.markupModel.removeAllHighlighters()
        highlightMacroContributions()
        highlightExpansionLinesFromCallSite()
        if (contributionPath.size == 1) {
            focusExpansionLocation(diagnosticOffset, diagnosticLength)
        }
        refreshHeader()
    }

    /** 显示当前宏来源链；点击任一上游宏名可回到该层展开文本。 */
    private fun createContributionBreadcrumbs(): JPanel? {
        if (contributionPath.size <= 1) return null
        return JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            contributionPath.forEachIndexed { index, view ->
                if (index > 0) add(JBLabel("›"))
                val label = view.macroName
                    ?: CangJieMacroBundle.message("macro.expansion.panel.contribution.root")
                add(JButton(label).apply {
                    isEnabled = index != contributionPath.lastIndex
                    addActionListener { showContributionPath(index) }
                })
            }
        }
    }

    /** 同步元信息、贡献图例与当前逐层下钻路径。 */
    private fun refreshHeader() {
        headerPanel.removeAll()
        val content = JPanel(BorderLayout())
        val infoPanel = createInfoPanel()
        createContributionLegend()?.let { infoPanel.add(it, BorderLayout.SOUTH) }
        content.add(infoPanel, BorderLayout.NORTH)
        createContributionBreadcrumbs()?.let { content.add(it, BorderLayout.SOUTH) }
        headerPanel.add(content, BorderLayout.CENTER)
        headerPanel.revalidate()
        headerPanel.repaint()
    }

    private fun contributionColor(depth: Int): Color = when (depth % 5) {
        0 -> JBColor(Color(232, 242, 255), Color(48, 66, 86))
        1 -> JBColor(Color(255, 239, 217), Color(88, 66, 42))
        2 -> JBColor(Color(231, 247, 234), Color(45, 77, 54))
        3 -> JBColor(Color(245, 235, 255), Color(72, 54, 91))
        else -> JBColor(Color(255, 234, 239), Color(86, 51, 62))
    }

    /** 从调用点诊断动作打开时，直接定位并标亮展开文本中的生成代码错误。 */
    private fun focusExpansionLocation(offset: Int?, length: Int?) {
        val start = offset?.takeIf { it in 0 until editor.document.textLength } ?: return
        val end = (start + (length ?: 1).coerceAtLeast(1)).coerceAtMost(editor.document.textLength)
        if (start < end) {
            editor.markupModel.addRangeHighlighter(
                start,
                end,
                HighlighterLayer.SELECTION,
                editor.colorsScheme.getAttributes(EditorColors.SEARCH_RESULT_ATTRIBUTES),
                HighlighterTargetArea.EXACT_RANGE,
            )
        }
        editor.caretModel.moveToOffset(start)
        editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
    }

    /**
     * 安装「Ctrl/Cmd + 单击 → 源位置」的锚点跳转。
     *
     * 只在有无障碍修饰键时接管点击：普通点击保持编辑器的既有选择行为，
     * 不加修饰键的跳转会让只读面板「点哪儿都跳走」，反而不好用。
     */
    private fun installAnchorNavigation(editor: EditorEx) {
        val navigator = sourceNavigator ?: return
        if (currentContributionView.lineAnchors.isEmpty()) return

        editor.addEditorMouseListener(object : EditorMouseListener {
            override fun mouseClicked(event: EditorMouseEvent) {
                val awtEvent = event.mouseEvent
                if (awtEvent.isConsumed) return
                if (!awtEvent.isControlDown && !awtEvent.isMetaDown) return
                if (staleIndicator.isStale) return

                val anchor = currentContributionView.lineAnchors.getOrNull(event.logicalPosition.line) ?: return
                awtEvent.consume()
                navigator.navigateTo(anchor.sourceLine, anchor.sourceColumn)
            }
        })
    }

    /**
     * 创建信息面板
     *
     * 元信息按「用户排查问题时真正会看的顺序」排列：来源（引擎/缓存）→ 宏名 →
     * 调用点 → 耗时 → 诊断数。缓存命中时耗时显示为「—」：缓存回放没有展开耗时可言，
     * 报 0ms 会被误读成「展开飞快」。
     */
    private fun createInfoPanel(): JPanel {
        val panel = JPanel().apply {
            layout = javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS)
            alignmentX = LEFT_ALIGNMENT
        }
        panel.border = BorderFactory.createEmptyBorder(0, 0, 5, 0)

        val sourceLabel = JBLabel(
            CangJieMacroBundle.message(
                "macro.expansion.panel.source.label",
                getSourceDisplayName(result.source)
            )
        )
        sourceLabel.border = JBUI.Borders.emptyRight(8)

        val macroName = currentContributionView.macroName
        val locationLabel = if (macroName != null) {
            JBLabel(CangJieMacroBundle.message("macro.expansion.panel.macro.label", macroName))
        } else {
            JBLabel(
                CangJieMacroBundle.message(
                    "macro.expansion.panel.location.label",
                    result.startOffset,
                    result.endOffset
                )
            )
        }
        locationLabel.border = JBUI.Borders.emptyRight(8)

        val callSiteLabel = sourceNavigator?.let { navigator ->
            JBLabel(
                CangJieMacroBundle.message(
                    "macro.expansion.panel.callsite.label",
                    navigator.displayName,
                    navigator.lineOf(result.startOffset),
                    navigator.columnOf(result.startOffset)
                )
            )
        } ?: JBLabel(
            CangJieMacroBundle.message("macro.expansion.panel.callsite.unknown")
        )

        panel.add(createInfoRow(sourceLabel, locationLabel, staleIndicator.label))
        panel.add(createInfoRow(callSiteLabel))

        val executionDetails = mutableListOf<JComponent>()
        executionDetails += JBLabel(
            CangJieMacroBundle.message(
                "macro.expansion.panel.elapsed.label",
                elapsedDisplay(result)
            )
        )
        if (result.diagnostics.isNotEmpty()) {
            executionDetails += JBLabel(
                CangJieMacroBundle.message(
                    "macro.expansion.panel.diagnostics.warning",
                    result.diagnostics.size
                )
            )
        }
        if (!result.compilerStdout.isNullOrBlank()) {
            executionDetails += createMacroExecutionLogButton()
        }
        panel.add(createInfoRow(*executionDetails.toTypedArray()))
        panel.add(createInfoRow(createOpenEditorButton(), createDiffButton(), createSnapshotButton()))
        panel.add(createInfoRow(createSnapshotCompareButton(), createCopyButton(), createExportButton()))

        return panel
    }

    /** 元信息和操作分行排列，避免窄弹窗中左右两组控件互相挤压或裁切。 */
    private fun createInfoRow(vararg components: JComponent): JPanel =
        JPanel(FlowLayout(FlowLayout.LEFT, 6, 1)).apply {
            alignmentX = LEFT_ALIGNMENT
            components.forEach(::add)
            maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
        }

    /** 宏实现经 `println` 等写入 stdout 的编译期执行日志。 */
    private fun createMacroExecutionLogButton(): JButton = JButton(
        CangJieMacroBundle.message("macro.expansion.panel.execution.log")
    ).apply {
        toolTipText = CangJieMacroBundle.message("macro.expansion.panel.execution.log.tooltip")
        addActionListener {
            MacroExecutionLogDialog(project, result.compilerStdout.orEmpty()).show()
        }
    }

    /** 耗时显示：缓存命中不报数字。 */
    private fun elapsedDisplay(result: MacroExpansionResult): String = when {
        result.source is MacroExpansionSource.Cache -> CangJieMacroBundle.message("macro.expansion.panel.elapsed.cache")
        result.elapsedMs > 0 -> "${result.elapsedMs} ms"
        else -> CangJieMacroBundle.message("macro.expansion.panel.elapsed.unknown")
    }

    private fun createCopyButton(): JButton = JButton(CangJieMacroBundle.message("macro.expansion.panel.copy")).apply {
        toolTipText = CangJieMacroBundle.message("macro.expansion.panel.copy.tooltip")
        addActionListener {
            CopyPasteManager.getInstance().setContents(StringSelection(result.expandedText))
        }
    }

    /** 创建带源宏调用语义上下文的只读 PSI 文件，供编辑器执行真实的仓颉符号解析。 */
    private fun createExpansionVirtualFile(): LightVirtualFile =
        ReadAction.compute<LightVirtualFile, RuntimeException> {
            val context = sourceNavigator?.expansionContext(result)
            val expansionFile = context?.let {
                CjPsiFactory.contextual(it).createFile(exportFileName(), result.expandedText)
            }
            val virtualFile = expansionFile?.virtualFile as? LightVirtualFile
                ?: LightVirtualFile(
                    exportFileName(),
                    CangJieFileType.INSTANCE,
                    result.expandedText,
                )
            if (context != null) {
                // PSIFileFactory 与 FileEditorManager 各自取得的 PSI 实例不共享 UserData；
                // 先初始化编辑器将使用的 PsiManager 实例，再把调用点语境交给语义解析。
                val editorPsiFile = PsiManager.getInstance(project).findFile(virtualFile) as? CjFile
                checkNotNull(editorPsiFile) { "The CangJie expansion virtual file must have CjFile PSI" }
                    .elementContext = context
            }
            virtualFile.apply { isWritable = false }
        }

    /** 在只读轻量虚拟文件中打开展开结果，复用宿主编辑器的搜索、折叠和语法高亮。 */
    private fun createOpenEditorButton(): JButton =
        JButton(CangJieMacroBundle.message("macro.expansion.panel.open.editor")).apply {
            toolTipText = CangJieMacroBundle.message("macro.expansion.panel.open.editor.tooltip")
            addActionListener {
                FileEditorManager.getInstance(project).openFile(expansionVirtualFile, true)
            }
        }

    /** 对比完整宏调用与生成文本；没有与本次编译输入一致的源码快照时禁用 diff。 */
    private fun createDiffButton(): JButton = JButton(CangJieMacroBundle.message("macro.expansion.panel.diff")).apply {
        toolTipText = CangJieMacroBundle.message("macro.expansion.panel.diff.tooltip")
        isEnabled = result.sourceText != null
        addActionListener {
            val sourceText = result.sourceText ?: return@addActionListener
            val factory = DiffContentFactory.getInstance()
            val request = SimpleDiffRequest(
                CangJieMacroBundle.message("macro.expansion.panel.diff.title", result.macroName ?: ""),
                factory.create(project, sourceText),
                factory.create(project, result.expandedText),
                CangJieMacroBundle.message("macro.expansion.panel.diff.before"),
                CangJieMacroBundle.message("macro.expansion.panel.diff.after"),
            )
            DiffManager.getInstance().showDiff(project, request)
        }
    }

    /** 保存当前展开文本作为宏调用的 golden 基线，供修改宏实现后的回归比较。 */
    private fun createSnapshotButton(): JButton = JButton(
        CangJieMacroBundle.message("macro.expansion.panel.snapshot.save")
    ).apply {
        toolTipText = CangJieMacroBundle.message("macro.expansion.panel.snapshot.save.tooltip")
        addActionListener {
            val descriptor = FileSaverDescriptor(
                CangJieMacroBundle.message("macro.expansion.panel.snapshot.save.title"),
                CangJieMacroBundle.message("macro.expansion.panel.snapshot.save.description"),
                "cj",
            )
            val saveFile = FileChooserFactory.getInstance()
                .createSaveFileDialog(descriptor, this@MacroExpansionPanel)
                .save(null as VirtualFile?, snapshotFileName()) ?: return@addActionListener
            val target = saveFile.virtualFile ?: return@addActionListener

            try {
                VfsUtil.saveText(target, result.expandedText)
            } catch (e: IOException) {
                Messages.showErrorDialog(
                    project,
                    CangJieMacroBundle.message("macro.expansion.panel.snapshot.operation.failed", e.message ?: ""),
                    CangJieMacroBundle.message("macro.expansion.panel.snapshot.save.title"),
                )
            }
        }
    }

    /** 选择先前保存的展开快照，与当前结果做 diff。 */
    private fun createSnapshotCompareButton(): JButton = JButton(
        CangJieMacroBundle.message("macro.expansion.panel.snapshot.compare")
    ).apply {
        toolTipText = CangJieMacroBundle.message("macro.expansion.panel.snapshot.compare.tooltip")
        addActionListener {
            val descriptor = FileChooserDescriptor(true, false, false, false, false, false)
                .withTitle(CangJieMacroBundle.message("macro.expansion.panel.snapshot.compare.title"))
                .withDescription(CangJieMacroBundle.message("macro.expansion.panel.snapshot.compare.description"))
                .withFileFilter { it.extension.equals("cj", ignoreCase = true) }
            FileChooser.chooseFile(descriptor, project, this@MacroExpansionPanel, null) { snapshot ->
                if (snapshot == null) return@chooseFile
                try {
                    val request = SimpleDiffRequest(
                        CangJieMacroBundle.message("macro.expansion.panel.snapshot.compare.title"),
                        DiffContentFactory.getInstance().create(project, VfsUtil.loadText(snapshot)),
                        DiffContentFactory.getInstance().create(project, result.expandedText),
                        CangJieMacroBundle.message("macro.expansion.panel.snapshot.compare.before"),
                        CangJieMacroBundle.message("macro.expansion.panel.snapshot.compare.after"),
                    )
                    DiffManager.getInstance().showDiff(project, request)
                } catch (e: IOException) {
                    Messages.showErrorDialog(
                        project,
                        CangJieMacroBundle.message("macro.expansion.panel.snapshot.operation.failed", e.message ?: ""),
                        CangJieMacroBundle.message("macro.expansion.panel.snapshot.compare.title"),
                    )
                }
            }
        }
    }

    /** 快照名携带源文件、宏名和调用偏移，便于在版本库中追踪对应调用。 */
    private fun snapshotFileName(): String {
        val sourceName = result.filePath.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".cj")
        val macroName = result.macroName?.replace(Regex("[^A-Za-z0-9_.-]"), "_") ?: "macro"
        return "$sourceName.$macroName.${result.startOffset}.snapshot.cj"
    }

    private fun createExportButton(): JButton = JButton(CangJieMacroBundle.message("macro.expansion.panel.export")).apply {
        toolTipText = CangJieMacroBundle.message("macro.expansion.panel.export.tooltip")
        addActionListener {
            val descriptor = FileSaverDescriptor(
                CangJieMacroBundle.message("macro.expansion.panel.export.dialog.title"),
                CangJieMacroBundle.message("macro.expansion.panel.export.dialog.description"),
                "cj"
            )
            val saveFile = FileChooserFactory.getInstance()
                .createSaveFileDialog(descriptor, this@MacroExpansionPanel)
                .save(null as VirtualFile?, exportFileName()) ?: return@addActionListener
            val target = saveFile.virtualFile ?: return@addActionListener

            try {
                VfsUtil.saveText(target, result.expandedText)
            } catch (e: IOException) {
                Messages.showErrorDialog(
                    project,
                    CangJieMacroBundle.message("macro.expansion.panel.export.failed", e.message ?: ""),
                    CangJieMacroBundle.message("macro.expansion.panel.export.dialog.title")
                )
            }
        }
    }

    /** 导出文件名：`<宏名>.expanded.cj`，无宏名时退回源文件名。 */
    private fun exportFileName(): String {
        val base = result.macroName
            ?: result.filePath.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".cj")
        return "$base.expanded.cj"
    }

    /**
     * 获取来源的显示名称
     */
    private fun getSourceDisplayName(source: MacroExpansionSource): String {
        return when (source) {
            is MacroExpansionSource.Engine ->
                CangJieMacroBundle.message("macro.expansion.panel.source.compiler", source.engine.displayName)

            is MacroExpansionSource.Cache -> {
                val engineHint = source.originalEngine?.displayName?.let { " ($it)" } ?: ""
                CangJieMacroBundle.message("macro.expansion.panel.source.cache") + engineHint
            }
        }
    }

    /**
     * 获取首选的可聚焦组件
     */
    fun getPreferredFocusableComponent(): JComponent {
        return editor.contentComponent
    }

    /**
     * 释放资源
     */
    fun dispose() {
        staleIndicator.dispose()
        EditorFactory.getInstance().releaseEditor(editor)
    }
}

/** 以可选择、只读文本显示宏函数在编译期写入 stdout 的内容。 */
internal class MacroExecutionLogDialog(
    project: Project,
    private val output: String,
) : DialogWrapper(project, true) {
    init {
        title = CangJieMacroBundle.message("macro.expansion.panel.execution.log.title")
        init()
    }

    override fun createCenterPanel(): JComponent = JBScrollPane(
        JTextArea(output).apply {
            isEditable = false
            font = Font(Font.MONOSPACED, Font.PLAIN, font.size)
            caretPosition = 0
        }
    ).apply {
        preferredSize = Dimension(760, 420)
    }
}

internal fun showMacroExecutionLog(project: Project, output: String) {
    MacroExecutionLogDialog(project, output).show()
}

/** 展开结果对应的源文档变更后，在预览中立即标明当前内容已过期。 */
private class MacroExpansionStaleIndicator(
    project: Project,
    filePath: String,
    expectedDocumentModificationStamp: Long?,
) {
    val label = JBLabel(CangJieMacroBundle.message("macro.expansion.panel.stale")).apply {
        isVisible = false
    }

    private var disposed = false
    private val sourceFile = ReadAction.compute<com.intellij.openapi.vfs.VirtualFile?, RuntimeException> {
        LocalFileSystem.getInstance().findFileByPath(filePath)
    }
    private val document: Document? = ReadAction.compute<Document?, RuntimeException> {
        sourceFile?.let(FileDocumentManager.getInstance()::getDocument)
    }
    private val validity = MacroSourceSnapshotValidity(
        expectedDocumentModificationStamp ?: currentDocumentModificationStamp(),
    )

    val isStale: Boolean
        get() = validity.isStale

    private fun currentDocumentModificationStamp(): Long? =
        document?.modificationStamp ?: sourceFile?.modificationStamp

    private val listener = object : DocumentListener {
        override fun beforeDocumentChange(event: DocumentEvent) = Unit

        override fun documentChanged(event: DocumentEvent) {
            validity.markStale()
            ApplicationManager.getApplication().invokeLater({
                if (!disposed) {
                    label.isVisible = true
                    label.parent?.revalidate()
                    label.parent?.repaint()
                }
            }, ModalityState.any())
        }
    }

    init {
        document?.addDocumentListener(listener)
        validity.observe(currentDocumentModificationStamp())
        label.isVisible = validity.isStale
    }

    fun dispose() {
        disposed = true
        document?.removeDocumentListener(listener)
    }
}

/**
 * 展开结果 → 源文件的定位器
 *
 * 只做两件事：把展开结果对回源文件，并把「源文件行列号 / 偏移量」互相换算。
 * 位置换算统一走 [FileDocumentManager] 的文档（与编辑器同一份文本），
 * 不自行读盘——否则未保存的改动会让跳转落到错误位置。
 */
internal class MacroSourceNavigator private constructor(
    private val project: Project,
    private val file: VirtualFile,
    val displayName: String,
    private val sourceContext: PsiElement?,
    private val sourceDocumentModificationStamp: Long,
) {

    private fun document(): Document? = ReadAction.compute<Document?, RuntimeException> {
        FileDocumentManager.getInstance().getDocument(file)
    }

    /** 展开结果必须仍对应当前源文档版本，旧 source anchor 不能映到已编辑文本。 */
    private fun isSourceSnapshotCurrent(): Boolean =
        (document()?.modificationStamp ?: file.modificationStamp) == sourceDocumentModificationStamp

    /** 选择本次展开的宏调用 PSI；编辑结果过期时仍保留源文件上下文，保证模块/包作用域可用。 */
    fun expansionContext(result: MacroExpansionResult): PsiElement? =
        ReadAction.compute<PsiElement?, RuntimeException> {
            val sourceFile = PsiManager.getInstance(project).findFile(file) as? CjFile ?: return@compute null
            val exactCall = PsiTreeUtil.findChildrenOfType(sourceFile, CjMacroExpression::class.java)
                .singleOrNull { expression ->
                    expression.textRange.startOffset == result.startOffset &&
                        expression.textRange.endOffset == result.endOffset
                }
            if (exactCall != null) return@compute exactCall

            val suppliedContext = sourceContext?.takeIf(PsiElement::isValid)
            if (suppliedContext is CjMacroExpression &&
                suppliedContext.textRange.startOffset == result.startOffset &&
                suppliedContext.textRange.endOffset == result.endOffset
            ) {
                return@compute suppliedContext
            }
            suppliedContext?.containingFile ?: sourceFile
        }

    /** 返回 source anchor 落入当前宏调用范围的展开文本行。 */
    fun expandedLinesMappedToCallSite(
        result: MacroExpansionResult,
        lineAnchors: List<MacroLineAnchor> = result.lineAnchors,
    ): List<Int> {
        if (!isSourceSnapshotCurrent()) return emptyList()
        val sourceDocument = document() ?: return emptyList()
        return lineAnchors.mapIndexedNotNull { expandedLine, anchor ->
            if (anchor.sourceLine !in 1..sourceDocument.lineCount || anchor.sourceColumn < 1) {
                return@mapIndexedNotNull null
            }
            val sourceLine = anchor.sourceLine - 1
            val lineStart = sourceDocument.getLineStartOffset(sourceLine)
            val lineEnd = sourceDocument.getLineEndOffset(sourceLine)
            val lineText = sourceDocument.getText(TextRange(lineStart, lineEnd))
            val utf16Column = MacroSourcePosition.utf16ColumnFromUtf8ByteColumn(lineText, anchor.sourceColumn)
            val sourceOffset = lineStart + utf16Column - 1
            if (sourceOffset !in lineStart..lineEnd) return@mapIndexedNotNull null
            expandedLine.takeIf { sourceOffset in result.startOffset..result.endOffset }
        }
    }

    /** 偏移量 → 行号（1-based）；文档不可得时回落到 0。 */
    fun lineOf(offset: Int): Int {
        val document = document() ?: return 0
        return document.getLineNumber(offset.coerceIn(0, document.textLength)) + 1
    }

    /** UTF-16 文档偏移 → UTF-8 字节列（1-based）；文档不可得时回落到 0。 */
    fun columnOf(offset: Int): Int {
        val document = document() ?: return 0
        val safeOffset = offset.coerceIn(0, document.textLength)
        val lineStart = document.getLineStartOffset(document.getLineNumber(safeOffset))
        val lineText = document.getText(TextRange(lineStart, safeOffset))
        return MacroSourcePosition.utf8ByteColumnFromUtf16Column(lineText, lineText.length + 1)
    }

    /**
     * 跳到源文件的指定行列（1-based）。
     *
     * 越界列夹到行尾；文档版本与展开输入不符时拒绝使用旧锚点。
     */
    fun navigateTo(line: Int, column: Int) {
        if (!isSourceSnapshotCurrent()) return
        val document = document() ?: return
        if (document.lineCount == 0) return
        val targetLine = (line - 1).coerceIn(0, document.lineCount - 1)
        val lineStart = document.getLineStartOffset(targetLine)
        val lineEnd = document.getLineEndOffset(targetLine)
        val lineText = document.getText(TextRange(lineStart, lineEnd))
        val utf16Column = MacroSourcePosition.utf16ColumnFromUtf8ByteColumn(lineText, column.coerceAtLeast(1))
        val offset = (lineStart + utf16Column - 1).coerceAtMost(lineEnd)
        OpenFileDescriptor(project, file, offset).navigate(true)
    }

    companion object {
        fun forResult(
            project: Project,
            result: MacroExpansionResult,
            sourceContext: PsiElement? = null,
        ): MacroSourceNavigator? {
            return ReadAction.compute<MacroSourceNavigator?, RuntimeException> {
                val context = sourceContext?.takeIf(PsiElement::isValid)
                val file = context?.containingFile?.virtualFile
                    ?: LocalFileSystem.getInstance().findFileByPath(result.filePath)
                    ?: return@compute null
                val sourceDocumentModificationStamp = result.sourceDocumentModificationStamp
                    ?: FileDocumentManager.getInstance().getDocument(file)?.modificationStamp
                    ?: file.modificationStamp
                MacroSourceNavigator(project, file, file.name, context, sourceDocumentModificationStamp)
            }
        }
    }
}

/**
 * 宏展开结果列表面板
 *
 * 显示文件中所有宏的展开结果。
 */
class MacroExpansionListPanel(
    private val project: Project,
    private val results: List<MacroExpansionResult>
) : JPanel(BorderLayout()) {

    private val editors = mutableListOf<EditorEx>()
    private val staleIndicators = mutableListOf<MacroExpansionStaleIndicator>()

    init {
        // 创建主面板
        val contentPanel = JPanel()
        contentPanel.layout = javax.swing.BoxLayout(contentPanel, javax.swing.BoxLayout.Y_AXIS)

        // 为每个结果创建一个展开面板
        for ((index, result) in results.withIndex()) {
            val itemPanel = createItemPanel(index, result)
            contentPanel.add(itemPanel)
            contentPanel.add(javax.swing.Box.createVerticalStrut(10))
        }

        // 添加滚动支持
        val scrollPane = JBScrollPane(contentPanel)
        scrollPane.border = BorderFactory.createEmptyBorder()

        add(scrollPane, BorderLayout.CENTER)

        // 设置首选大小
        preferredSize = Dimension(700, 500)
        border = JBUI.Borders.empty(5)
    }

    /**
     * 为单个结果创建面板
     */
    private fun createItemPanel(index: Int, result: MacroExpansionResult): JPanel {
        val panel = JPanel(BorderLayout())
        val title = if (result.macroName != null) {
            "@${result.macroName}"
        } else {
            CangJieMacroBundle.message(
                "macro.expansion.list.item.title",
                index + 1,
                result.startOffset,
                result.endOffset
            )
        }
        panel.border = BorderFactory.createTitledBorder(title)
        val staleIndicator = MacroExpansionStaleIndicator(
            project,
            result.filePath,
            result.sourceDocumentModificationStamp,
        )
        staleIndicators += staleIndicator
        panel.add(staleIndicator.label, BorderLayout.NORTH)

        // 创建编辑器
        val document = EditorFactory.getInstance().createDocument(result.expandedText)
        val editor = EditorFactory.getInstance().createEditor(document, project) as EditorEx
        editors.add(editor)

        // 配置编辑器
        configureEditor(editor)
        setupHighlighting(editor)

        // 限制高度
        editor.component.preferredSize = Dimension(650, minOf(200, result.expandedText.lines().size * 20 + 40))

        panel.add(editor.component, BorderLayout.CENTER)

        return panel
    }

    /**
     * 配置编辑器
     */
    private fun configureEditor(editor: EditorEx) {
        val settings = editor.settings
        settings.isLineNumbersShown = true
        settings.isWhitespacesShown = false
        settings.isLineMarkerAreaShown = false
        settings.isIndentGuidesShown = true
        settings.isFoldingOutlineShown = false
        settings.additionalColumnsCount = 1
        settings.additionalLinesCount = 1
        settings.isCaretRowShown = false

        editor.isViewer = true
        editor.colorsScheme = EditorColorsManager.getInstance().globalScheme
    }

    /**
     * 设置语法高亮
     */
    private fun setupHighlighting(editor: EditorEx) {
        val fileType = FileTypeManager.getInstance().getFileTypeByExtension("cj")
        val highlighter = EditorHighlighterFactory.getInstance().createEditorHighlighter(
            project,
            fileType
        )
        editor.highlighter = highlighter
    }

    /**
     * 获取首选的可聚焦组件
     */
    fun getPreferredFocusableComponent(): JComponent {
        return this
    }

    /**
     * 释放资源
     */
    fun dispose() {
        for (editor in editors) {
            EditorFactory.getInstance().releaseEditor(editor)
        }
        editors.clear()
        for (staleIndicator in staleIndicators) {
            staleIndicator.dispose()
        }
        staleIndicators.clear()
    }
}
