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
 * The use of this software is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.macro.ui

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseListener
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.ListPopupStep
import com.intellij.openapi.ui.popup.PopupStep
import com.intellij.openapi.ui.popup.util.BaseListPopupStep
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.InplaceButton
import com.intellij.util.ui.JBUI
import org.cangnova.cangjie.lang.CangJieFileType
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.macro.service.DiagnosticLevel
import org.cangnova.cangjie.macro.service.MacroDiagnostic
import org.cangnova.cangjie.macro.service.MacroExpansionContribution
import org.cangnova.cangjie.macro.service.MacroExpansionResult
import org.cangnova.cangjie.macro.service.MacroExpansionSource
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.psi.CjPsiFactory
import org.cangnova.cangjie.psi.elementContext
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.datatransfer.StringSelection
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.io.IOException
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.SwingConstants

/**
 * 宏展开预览面板（原型「宏展开预览」）。
 *
 * 垂直顺序与原型一致：
 *
 * 1. 元信息行：来源 | 宏 | 调用点 | 耗时 | 诊断 | 过期 | 重新展开
 * 2. 贡献图例行：每个宏一层，色点与代码区左缘色带同色
 * 3. 下钻目标行：进入直接嵌套宏的展开结果
 * 4. 路径面包屑：Root › 各层宏名，可回到任意上游层级
 * 5. 操作栏：打开编辑器 / 源码对比 / 保存快照 / 快照对比 / 复制 / 导出 / 执行日志
 * 6. 代码区：原生只读编辑器，行号、语法高亮、左缘贡献色带、调用点映射行底色
 *
 * 样式全部使用平台控件与主题色。信息行按窗口宽度换行；窄窗时图例与下钻目标
 * 只保留前几项并把剩余项收进下拉列表，最小宽度下操作栏退化为图标按钮 + 溢出菜单。
 * 信息区放在无边框滚动视口中，超出高度上限时由平台滚动条接管，代码区始终保留
 * 最小可读高度。
 */
class MacroExpansionPanel(
    private val project: Project,
    private val result: MacroExpansionResult,
    private val diagnosticOffset: Int? = null,
    private val diagnosticLength: Int? = null,
    private val sourceContext: PsiElement? = null,
    private val onReexpand: (() -> Unit)? = null,
) : JPanel(BorderLayout(0, 0)) {

    private val contributionPath = mutableListOf<MacroExpansionDrilldownView>()
    private val codeView = MacroExpansionPreviewCode(project, result)
    private val header = MacroExpansionPreviewHeader()
    private val toolbarRow = MacroExpansionPreviewHeader.wrappingRow(MacroExpansionStyle.TOOLBAR_GAP)
    private val toolbarHost = ToolbarRowHost(toolbarRow)
    private val headerHost = PreviewHeaderHost(header, toolbarHost)

    /** 展开文本 → 源文件定位；源文件不可得时为 null（面板退化为纯查看）。 */
    private val sourceNavigator: MacroSourceNavigator? =
        MacroSourceNavigator.forResult(project, result, sourceContext)

    private val staleIndicator = MacroExpansionStaleIndicator(
        project,
        result.filePath,
        result.sourceDocumentModificationStamp,
        onVisibilityChanged = ::refreshInfoArea,
    )

    private val expansionVirtualFile: LightVirtualFile by lazy(::createExpansionVirtualFile)

    private var responsiveMode = ResponsiveMode.WIDE
    private var lastKnownWidth = -1
    private var rebuilding = false
    private var disposed = false

    private val currentView: MacroExpansionDrilldownView
        get() = contributionPath.last()

    private val toolbarItems: List<ToolbarItem> by lazy(::createToolbarItems)

    init {
        contributionPath += MacroExpansionDrilldownView.from(result)

        isOpaque = false
        border = JBUI.Borders.empty(
            MacroExpansionStyle.VERTICAL_PADDING,
            MacroExpansionStyle.HORIZONTAL_PADDING,
        )

        add(headerHost, BorderLayout.NORTH)
        add(codeView.editor.component, BorderLayout.CENTER)

        renderCurrentView(initial = true)
        installAnchorNavigation()
        addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) {
                refreshResponsiveLayout()
            }
        })
    }

    // ------------------------------------------------------------------ 尺寸

    override fun getPreferredSize(): Dimension {
        val width = JBUI.scale(MacroExpansionStyle.PREFERRED_WIDTH)
        val contentWidth = (width - insets.left - insets.right).coerceAtLeast(1)
        val height = headerHost.preferredHeightForWidth(contentWidth) +
            codeView.preferredHeight() +
            insets.top + insets.bottom
        return Dimension(width, height.coerceAtMost(JBUI.scale(MacroExpansionStyle.PANEL_MAX_HEIGHT)))
    }

    override fun getMinimumSize(): Dimension = Dimension(
        JBUI.scale(MacroExpansionStyle.MINIMUM_WIDTH),
        JBUI.scale(MacroExpansionStyle.MINIMUM_PANEL_HEIGHT),
    )

    override fun doLayout() {
        refreshResponsiveLayout()
        super.doLayout()
    }

    /**
     * 宽度跨断点时重组信息行：图例 / 下钻目标折叠，操作栏在图标模式与文字模式间切换。
     *
     * 只在断点变化时重建控件；同一断点内的连续缩放交给换行布局重新测量，
     * 避免拖动窗口时反复销毁重建按钮。
     */
    private fun refreshResponsiveLayout() {
        val width = width
        if (width <= 0 || rebuilding) return
        val mode = ResponsiveMode.forWidth(width)
        if (mode == responsiveMode && width == lastKnownWidth) return

        lastKnownWidth = width
        if (mode == responsiveMode) {
            header.revalidate()
            toolbarRow.revalidate()
            return
        }
        responsiveMode = mode
        rebuildSections()
    }

    // ------------------------------------------------------------------ 渲染

    /** 刷新文本、来源标注、信息行与窗口尺寸。 */
    private fun renderCurrentView(initial: Boolean = false) {
        codeView.render(currentView, sourceNavigator, staleIndicator.isStale)
        if (initial) {
            codeView.focus(diagnosticOffset, diagnosticLength)
        }
        rebuildSections()
        revalidate()
        repaint()
    }

    /** 过期提示出现/消失后，元信息行高度会变化，需要重新测量信息区。 */
    private fun refreshInfoArea() {
        if (disposed) return
        header.revalidate()
        headerHost.revalidate()
        revalidate()
        repaint()
    }

    /** 按顺序重建信息分区与操作栏；[rebuilding] 防止布局回调重入。 */
    private fun rebuildSections() {
        if (rebuilding) return
        rebuilding = true
        try {
            val sections = mutableListOf<JComponent>()
            sections += createMetaSection()
            createLegendSection()?.let(sections::add)
            createDrilldownSection()?.let(sections::add)
            sections += createBreadcrumbSection()
            header.setSections(sections)
            rebuildToolbar()
            revalidate()
            repaint()
        } finally {
            rebuilding = false
        }
    }

    private fun newRow(): JPanel = MacroExpansionPreviewHeader.wrappingRow()

    private fun caption(text: String): JBLabel = MacroExpansionStyle.secondaryLabel(text)

    private fun metaLabel(
        icon: Icon?,
        text: String,
        tooltip: String? = null,
        foreground: java.awt.Color? = null,
    ): JBLabel = JBLabel(text, icon, SwingConstants.LEADING).apply {
        iconTextGap = JBUI.scale(MacroExpansionStyle.ICON_TEXT_GAP)
        this.toolTipText = tooltip
        foreground?.let { this.foreground = it }
    }

    // ------------------------------------------------------------------ ① 元信息

    /** 元信息行：来源 | 宏 | 调用点 | 耗时 | 诊断 | 过期 | 重新展开。 */
    private fun createMetaSection(): JPanel {
        val row = newRow()

        row += metaLabel(
            iconOfSource(),
            CangJieMacroBundle.message("macro.expansion.panel.source.label", sourceDisplayName()),
        )

        val macroName = currentView.macroName
        if (macroName != null) {
            row += metaLabel(
                MacroExpansionStyle.macroIcon,
                CangJieMacroBundle.message("macro.expansion.panel.macro.label", "@$macroName"),
                tooltip = "@$macroName",
            )
        } else {
            row += metaLabel(
                MacroExpansionStyle.callSiteIcon,
                CangJieMacroBundle.message(
                    "macro.expansion.panel.location.label",
                    result.startOffset,
                    result.endOffset,
                ),
            )
        }

        row += metaLabel(MacroExpansionStyle.callSiteIcon, callSiteText())
        row += metaLabel(
            MacroExpansionStyle.elapsedIcon,
            CangJieMacroBundle.message("macro.expansion.panel.elapsed.label", elapsedDisplay()),
        )
        diagnosticBadge()?.let { row += it }

        row += staleIndicator.label
        if (onReexpand != null) {
            row += createReexpandButton()
        }
        return row
    }

    private fun iconOfSource(): Icon = when (result.source) {
        is MacroExpansionSource.Engine -> MacroExpansionStyle.sourceEngineIcon
        is MacroExpansionSource.Cache -> MacroExpansionStyle.sourceCacheIcon
    }

    private fun callSiteText(): String = sourceNavigator?.let { navigator ->
        CangJieMacroBundle.message(
            "macro.expansion.panel.callsite.label",
            navigator.displayName,
            navigator.lineOf(result.startOffset),
            navigator.columnOf(result.startOffset),
        )
    } ?: CangJieMacroBundle.message("macro.expansion.panel.callsite.unknown")

    /**
     * 诊断信息：含 ERROR 时用错误色与错误图标，仅警告 / 信息时用警告色。
     * 悬浮提示逐条列出诊断全文与位置；无诊断时整项不出现。
     */
    private fun diagnosticBadge(): JComponent? {
        val diagnostics = result.diagnostics
        if (diagnostics.isEmpty()) return null

        val hasErrors = diagnostics.any { it.level == DiagnosticLevel.ERROR }
        return metaLabel(
            if (hasErrors) MacroExpansionStyle.errorIcon else MacroExpansionStyle.warningIcon,
            CangJieMacroBundle.message("macro.expansion.panel.diagnostics.badge", diagnostics.size),
            tooltip = diagnostics.joinToString(separator = "\n", transform = ::diagnosticLine),
            foreground = if (hasErrors) MacroExpansionStyle.errorForeground else MacroExpansionStyle.warningForeground,
        )
    }

    private fun diagnosticLine(diagnostic: MacroDiagnostic): String = buildString {
        append('[').append(diagnostic.level.name).append("] ").append(diagnostic.message)
        if (diagnostic.line != null) {
            append(" (")
                .append(diagnostic.fileName ?: result.filePath)
                .append(':')
                .append(diagnostic.line)
            diagnostic.column?.let { append(':').append(it) }
            append(')')
        }
    }

    /** 重新运行当前宏展开，并由调用方替换旧预览窗口。 */
    private fun createReexpandButton(): JButton =
        JButton(
            CangJieMacroBundle.message("macro.expansion.panel.reexpand"),
            MacroExpansionStyle.reexpandIcon,
        ).apply {
            toolTipText = CangJieMacroBundle.message("macro.expansion.panel.reexpand.tooltip")
            addActionListener { onReexpand?.invoke() }
        }

    // ------------------------------------------------------------------ ② 贡献图例

    /** 贡献图例：色点 + 「宏名 · 第 N 层」，与代码区左缘色带同色。 */
    private fun createLegendSection(): JPanel? {
        val items = legendItems()
        if (items.isEmpty()) return null

        val row = newRow()
        row += caption(CangJieMacroBundle.message("macro.expansion.panel.contribution.legend"))

        val visibleCount = if (responsiveMode == ResponsiveMode.WIDE) items.size else minOf(2, items.size)
        items.take(visibleCount).forEach { contribution ->
            row += JBLabel(
                CangJieMacroBundle.message(
                    "macro.expansion.panel.contribution",
                    contribution.macroName,
                    contribution.expansionDepth + 1,
                ),
                ContributionDotIcon(MacroExpansionStyle.contributionAccent(contribution.expansionDepth)),
                SwingConstants.LEADING,
            ).apply {
                iconTextGap = JBUI.scale(MacroExpansionStyle.ICON_TEXT_GAP)
                toolTipText = contribution.macroName
            }
        }

        if (visibleCount < items.size) {
            row += InplaceButton(
                CangJieMacroBundle.message("macro.expansion.panel.contribution.legend.more"),
                MacroExpansionStyle.chevronDownIcon,
            ) {
                showEntriesPopup(
                    row,
                    CangJieMacroBundle.message("macro.expansion.panel.contribution.legend"),
                    items.map { contribution ->
                        PopupEntry(
                            CangJieMacroBundle.message(
                                "macro.expansion.panel.contribution",
                                contribution.macroName,
                                contribution.expansionDepth + 1,
                            ),
                            ContributionDotIcon(MacroExpansionStyle.contributionAccent(contribution.expansionDepth)),
                        )
                    },
                )
            }
        }
        return row
    }

    private fun legendItems(): List<MacroExpansionContribution> = currentView.contributions
        .distinctBy { it.expansionDepth to it.macroName }
        .sortedWith(compareBy<MacroExpansionContribution>({ it.expansionDepth }, { it.macroName }))

    // ------------------------------------------------------------------ ③ 下钻目标

    /** 下钻目标：独立成行，与仅用于识别来源的图例区分。 */
    private fun createDrilldownSection(): JPanel? {
        val nested = currentView.nestedContributions
        if (nested.isEmpty()) return null

        val row = newRow()
        row += caption(CangJieMacroBundle.message("macro.expansion.panel.contribution.drilldown.label"))

        val visibleCount = when (responsiveMode) {
            ResponsiveMode.WIDE -> nested.size
            ResponsiveMode.TABLET -> minOf(2, nested.size)
            ResponsiveMode.COMPACT -> 1
        }
        nested.take(visibleCount).forEach { contribution ->
            row += drilldownButton(contribution)
        }

        if (visibleCount < nested.size) {
            row += InplaceButton(
                CangJieMacroBundle.message("macro.expansion.panel.contribution.drilldown.more"),
                MacroExpansionStyle.chevronDownIcon,
            ) {
                showEntriesPopup(
                    row,
                    CangJieMacroBundle.message("macro.expansion.panel.contribution.drilldown.label"),
                    nested.drop(visibleCount).map { contribution ->
                        PopupEntry(
                            CangJieMacroBundle.message(
                                "macro.expansion.panel.contribution.drilldown.enter",
                                contribution.macroName,
                            ),
                            MacroExpansionStyle.drilldownIcon,
                        ) { enterNestedContribution(contribution) }
                    },
                )
            }
        }
        return row
    }

    private fun drilldownButton(contribution: MacroExpansionContribution): JButton =
        JButton(
            CangJieMacroBundle.message(
                "macro.expansion.panel.contribution.drilldown.enter",
                contribution.macroName,
            ),
            MacroExpansionStyle.drilldownIcon,
        ).apply {
            toolTipText = CangJieMacroBundle.message(
                "macro.expansion.panel.contribution.drilldown.tooltip",
            )
            addActionListener { enterNestedContribution(contribution) }
        }

    // ------------------------------------------------------------------ ④ 路径面包屑

    /** 路径面包屑：Root › 各层宏名；点击任一上游层级回到该层展开文本。 */
    private fun createBreadcrumbSection(): JPanel {
        val row = newRow()

        row += ActionLink(CangJieMacroBundle.message("macro.expansion.panel.contribution.root")).apply {
            icon = MacroExpansionStyle.rootIcon
            iconTextGap = JBUI.scale(MacroExpansionStyle.ICON_TEXT_GAP)
            autoHideOnDisable = false
            isEnabled = contributionPath.size > 1
            toolTipText = CangJieMacroBundle.message("macro.expansion.panel.contribution.root.tooltip")
            addActionListener { showContributionPath(0) }
        }

        contributionPath.forEachIndexed { index, view ->
            row += MacroExpansionStyle.secondaryLabel("›")
            val label = view.macroName
                ?: CangJieMacroBundle.message("macro.expansion.panel.contribution.root")
            if (index == contributionPath.lastIndex) {
                row += JBLabel(label).apply { toolTipText = label }
            } else {
                row += ActionLink(label).apply {
                    toolTipText = label
                    addActionListener { showContributionPath(index) }
                }
            }
        }
        return row
    }

    // ------------------------------------------------------------------ ⑤ 操作栏

    /** 操作栏：宽窗显示图标 + 文本；最小宽度只保留前三项图标，其余收进溢出菜单。 */
    private fun rebuildToolbar() {
        toolbarRow.removeAll()
        val items = toolbarItems

        if (responsiveMode == ResponsiveMode.COMPACT) {
            items.take(3).forEach { item -> toolbarRow += compactToolbarButton(item) }
            val overflow = items.drop(3)
            if (overflow.isNotEmpty()) {
                toolbarRow += InplaceButton(
                    CangJieMacroBundle.message("macro.expansion.panel.more.actions"),
                    MacroExpansionStyle.moreIcon,
                ) {
                    showActionsMenu(overflow)
                }
            }
        } else {
            items.forEach { item -> toolbarRow += wideToolbarButton(item) }
        }
        toolbarRow.revalidate()
        toolbarRow.repaint()
    }

    private fun wideToolbarButton(item: ToolbarItem): JButton = JButton(item.text, item.icon).apply {
        toolTipText = item.tooltip
        isEnabled = item.enabled
        margin = JBUI.insets(2, 8)
        addActionListener { item.perform() }
    }

    private fun compactToolbarButton(item: ToolbarItem): JButton = JButton(item.icon).apply {
        toolTipText = item.tooltip
        accessibleContext.accessibleName = item.tooltip
        isEnabled = item.enabled
        margin = JBUI.insets(4)
        addActionListener { item.perform() }
    }

    private fun showActionsMenu(items: List<ToolbarItem>) {
        val menu = JPopupMenu()
        items.forEach { item ->
            menu.add(JMenuItem(item.text, item.icon).apply {
                isEnabled = item.enabled
                addActionListener { item.perform() }
            })
        }
        menu.show(toolbarRow, toolbarRow.width - menu.preferredSize.width, toolbarRow.height)
    }

    private fun createToolbarItems(): List<ToolbarItem> = listOf(
        ToolbarItem(
            CangJieMacroBundle.message("macro.expansion.panel.open.editor"),
            MacroExpansionStyle.openEditorIcon,
            CangJieMacroBundle.message("macro.expansion.panel.open.editor.tooltip"),
        ) {
            FileEditorManager.getInstance(project).openFile(expansionVirtualFile, true)
        },
        ToolbarItem(
            CangJieMacroBundle.message("macro.expansion.panel.diff"),
            MacroExpansionStyle.diffIcon,
            CangJieMacroBundle.message("macro.expansion.panel.diff.tooltip"),
            enabled = result.sourceText != null,
        ) { showCallSiteDiff() },
        ToolbarItem(
            CangJieMacroBundle.message("macro.expansion.panel.snapshot.save"),
            MacroExpansionStyle.snapshotSaveIcon,
            CangJieMacroBundle.message("macro.expansion.panel.snapshot.save.tooltip"),
        ) { saveSnapshot() },
        ToolbarItem(
            CangJieMacroBundle.message("macro.expansion.panel.snapshot.compare"),
            MacroExpansionStyle.snapshotCompareIcon,
            CangJieMacroBundle.message("macro.expansion.panel.snapshot.compare.tooltip"),
        ) { compareSnapshot() },
        ToolbarItem(
            CangJieMacroBundle.message("macro.expansion.panel.copy"),
            MacroExpansionStyle.copyIcon,
            CangJieMacroBundle.message("macro.expansion.panel.copy.tooltip"),
        ) { CopyPasteManager.getInstance().setContents(StringSelection(result.expandedText)) },
        ToolbarItem(
            CangJieMacroBundle.message("macro.expansion.panel.export"),
            MacroExpansionStyle.exportIcon,
            CangJieMacroBundle.message("macro.expansion.panel.export.tooltip"),
        ) { exportExpansion() },
        ToolbarItem(
            CangJieMacroBundle.message("macro.expansion.panel.execution.log"),
            MacroExpansionStyle.executionLogIcon,
            CangJieMacroBundle.message("macro.expansion.panel.execution.log.tooltip"),
            enabled = !result.compilerStdout.isNullOrBlank(),
        ) { showMacroExecutionLog(project, result.compilerStdout.orEmpty()) },
    )

    /** 对比完整宏调用与生成文本；没有与本次编译输入一致的源码快照时禁用。 */
    private fun showCallSiteDiff() {
        val sourceText = result.sourceText ?: return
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

    /** 保存当前展开文本作为 golden 基线，供修改宏实现后的回归比较。 */
    private fun saveSnapshot() {
        val descriptor = FileSaverDescriptor(
            CangJieMacroBundle.message("macro.expansion.panel.snapshot.save.title"),
            CangJieMacroBundle.message("macro.expansion.panel.snapshot.save.description"),
            "cj",
        )
        val saveFile = FileChooserFactory.getInstance()
            .createSaveFileDialog(descriptor, this)
            .save(null as VirtualFile?, snapshotFileName()) ?: return
        writeTextSafely(
            target = saveFile.virtualFile ?: return,
            text = result.expandedText,
            failureTitle = CangJieMacroBundle.message("macro.expansion.panel.snapshot.save.title"),
            failureMessage = "macro.expansion.panel.snapshot.operation.failed",
        )
    }

    /** 选择先前保存的展开快照，与当前结果做 diff。 */
    private fun compareSnapshot() {
        val descriptor = FileChooserDescriptor(true, false, false, false, false, false)
            .withTitle(CangJieMacroBundle.message("macro.expansion.panel.snapshot.compare.title"))
            .withDescription(CangJieMacroBundle.message("macro.expansion.panel.snapshot.compare.description"))
            .withFileFilter { it.extension.equals("cj", ignoreCase = true) }
        FileChooser.chooseFile(descriptor, project, this, null) { snapshot ->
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

    private fun exportExpansion() {
        val descriptor = FileSaverDescriptor(
            CangJieMacroBundle.message("macro.expansion.panel.export.dialog.title"),
            CangJieMacroBundle.message("macro.expansion.panel.export.dialog.description"),
            "cj",
        )
        val saveFile = FileChooserFactory.getInstance()
            .createSaveFileDialog(descriptor, this)
            .save(null as VirtualFile?, exportFileName()) ?: return
        writeTextSafely(
            target = saveFile.virtualFile ?: return,
            text = result.expandedText,
            failureTitle = CangJieMacroBundle.message("macro.expansion.panel.export.dialog.title"),
            failureMessage = "macro.expansion.panel.export.failed",
        )
    }

    private fun writeTextSafely(target: VirtualFile, text: String, failureTitle: String, failureMessage: String) {
        try {
            com.intellij.openapi.application.WriteAction.run<IOException> {
                VfsUtil.saveText(target, text)
            }
        } catch (e: IOException) {
            Messages.showErrorDialog(
                project,
                CangJieMacroBundle.message(failureMessage, e.message ?: ""),
                failureTitle,
            )
        }
    }

    // ------------------------------------------------------------------ 下钻

    /** 切到指定嵌套片段，并继续使用该片段自己的层级与源锚点。 */
    private fun enterNestedContribution(contribution: MacroExpansionContribution) {
        contributionPath += currentView.enter(contribution)
        renderCurrentView()
    }

    /** 返回面包屑中选择的层级。 */
    private fun showContributionPath(index: Int) {
        while (contributionPath.lastIndex > index) {
            contributionPath.removeAt(contributionPath.lastIndex)
        }
        renderCurrentView()
    }

    // ------------------------------------------------------------------ 通用弹层

    private data class PopupEntry(
        val text: String,
        val icon: Icon?,
        val perform: (() -> Unit)? = null,
    )

    /** 用平台列表弹窗展示被折叠的图例 / 下钻项。 */
    private fun showEntriesPopup(anchor: JComponent, title: String, entries: List<PopupEntry>) {
        if (entries.isEmpty()) return
        val step: ListPopupStep<PopupEntry> = object : BaseListPopupStep<PopupEntry>(title, entries) {
            override fun getTextFor(value: PopupEntry): String = value.text

            override fun getIconFor(value: PopupEntry): Icon? = value.icon

            override fun onChosen(selectedValue: PopupEntry, finalChoice: Boolean): PopupStep<*>? {
                selectedValue.perform?.invoke()
                return null
            }
        }
        JBPopupFactory.getInstance().createListPopup(step).showUnderneathOf(anchor)
    }

    // ------------------------------------------------------------------ 代码区交互

    /**
     * 安装「Ctrl/Cmd + 单击 → 源位置」的锚点跳转。
     *
     * 只在按下修饰键时接管点击：普通点击保持编辑器既有的选择行为，
     * 无修饰键跳转会让只读面板「点哪儿都跳走」，反而不好用。
     */
    private fun installAnchorNavigation() {
        val navigator = sourceNavigator ?: return

        codeView.editor.addEditorMouseListener(object : EditorMouseListener {
            override fun mouseClicked(event: EditorMouseEvent) {
                val awtEvent = event.mouseEvent
                if (awtEvent.isConsumed) return
                if (!awtEvent.isControlDown && !awtEvent.isMetaDown) return
                if (staleIndicator.isStale) return

                val anchor = currentView.lineAnchors.getOrNull(event.logicalPosition.line) ?: return
                awtEvent.consume()
                navigator.navigateTo(anchor.sourceLine, anchor.sourceColumn)
            }
        })
    }

    // ------------------------------------------------------------------ 元数据

    /** 耗时显示：缓存命中不报数字（缓存回放没有展开耗时可言，报 0ms 会被误读）。 */
    private fun elapsedDisplay(): String = when {
        result.source is MacroExpansionSource.Cache -> CangJieMacroBundle.message("macro.expansion.panel.elapsed.cache")
        result.elapsedMs > 0 -> "${result.elapsedMs} ms"
        else -> CangJieMacroBundle.message("macro.expansion.panel.elapsed.unknown")
    }

    private fun sourceDisplayName(): String = when (val source = result.source) {
        is MacroExpansionSource.Engine ->
            CangJieMacroBundle.message("macro.expansion.panel.source.compiler", source.engine.displayName)

        is MacroExpansionSource.Cache -> {
            val engineName = source.originalEngine?.displayName
            if (engineName.isNullOrBlank()) {
                CangJieMacroBundle.message("macro.expansion.panel.source.cache")
            } else {
                CangJieMacroBundle.message("macro.expansion.panel.source.cache.engine", engineName)
            }
        }
    }

    /** 导出文件名：`<宏名>.expanded.cj`，无宏名时退回源文件名。 */
    private fun exportFileName(): String {
        val base = result.macroName
            ?: result.filePath.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".cj")
        return "$base.expanded.cj"
    }

    /** 快照名携带源文件、宏名与调用偏移，便于在版本库中追踪对应调用。 */
    private fun snapshotFileName(): String {
        val sourceName = result.filePath.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".cj")
        val macroName = result.macroName?.replace(Regex("[^A-Za-z0-9_.-]"), "_") ?: "macro"
        return "$sourceName.$macroName.${result.startOffset}.snapshot.cj"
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

    /** 首选可聚焦组件。 */
    fun getPreferredFocusableComponent(): JComponent = codeView.editor.contentComponent

    /** 释放资源。 */
    fun dispose() {
        disposed = true
        staleIndicator.dispose()
        codeView.dispose()
    }

    // ------------------------------------------------------------------ 内部类型

    /**
     * 操作栏容器：按父容器宽度测量换行后的真实高度。
     *
     * 不能只依赖行自身的 `preferredSize`——窗口缩放后行宽还是上一轮的，
     * 父容器布局会拿到过期高度。这里显式用目标宽度测量。
     */
    private class ToolbarRowHost(private val row: JPanel) : JPanel(BorderLayout()) {
        init {
            isOpaque = false
            border = JBUI.Borders.compound(
                JBUI.Borders.empty(MacroExpansionStyle.HEADER_TOOLBAR_GAP, 0, 6, 0),
                JBUI.Borders.customLineBottom(MacroExpansionStyle.separator),
            )
            add(row, BorderLayout.CENTER)
        }

        fun preferredHeightForWidth(width: Int): Int {
            val rowWidth = (width - insets.left - insets.right).coerceAtLeast(1)
            val rowHeight = (row.layout as MacroExpansionWrapLayout).sizeForWidth(row, rowWidth).height
            return rowHeight + insets.top + insets.bottom
        }

        override fun getPreferredSize(): Dimension {
            val available = availableContentWidth()
            return Dimension(available, preferredHeightForWidth(available))
        }
    }

    /** 信息区 + 操作栏的北侧容器：高度完全由目标宽度决定。 */
    private class PreviewHeaderHost(
        private val header: MacroExpansionPreviewHeader,
        private val toolbar: ToolbarRowHost,
    ) : JPanel(BorderLayout(0, 0)) {
        init {
            isOpaque = false
            add(header, BorderLayout.CENTER)
            add(toolbar, BorderLayout.SOUTH)
        }

        fun preferredHeightForWidth(width: Int): Int =
            header.preferredHeightForWidth(width) + toolbar.preferredHeightForWidth(width)

        override fun getPreferredSize(): Dimension {
            val available = availableContentWidth()
            return Dimension(available, preferredHeightForWidth(available) + insets.top + insets.bottom)
        }
    }

    private enum class ResponsiveMode {
        WIDE,
        TABLET,
        COMPACT;

        companion object {
            fun forWidth(width: Int): ResponsiveMode = when {
                width >= JBUI.scale(MacroExpansionStyle.TABLET_WIDTH) -> WIDE
                width >= JBUI.scale(MacroExpansionStyle.COMPACT_WIDTH) -> TABLET
                else -> COMPACT
            }
        }
    }

    private data class ToolbarItem(
        val text: String,
        val icon: Icon,
        val tooltip: String,
        val enabled: Boolean = true,
        val perform: () -> Unit,
    )
}

/** 换行行容器的局部 DSL：`row += control` 等价于 `row.add(control)`。 */
private operator fun JPanel.plusAssign(component: Component) {
    add(component)
}

/**
 * 父容器实际能分配的内容宽度：父宽减去父容器左右内边距。
 *
 * 若直接用 `parent.width`，弹窗的左右留白会被算进内容宽度，换行数偏少、
 * 首选高度偏小，内容随后被滚动视口裁切。
 */
private fun Component.availableContentWidth(): Int {
    val parentComponent = parent
    if (parentComponent != null && parentComponent.width > 0) {
        val horizontalInsets = (parentComponent as? Container)?.insets?.let { it.left + it.right } ?: 0
        return (parentComponent.width - horizontalInsets).coerceAtLeast(1)
    }
    return width.takeIf { it > 0 } ?: JBUI.scale(MacroExpansionStyle.PREFERRED_WIDTH)
}
