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

import com.intellij.icons.AllIcons
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.cangnova.cangjie.icon.CangJieBaseResourcesIcons
import java.awt.Color
import javax.swing.Icon

/**
 * 宏展开预览的尺寸 token 与语义色。
 *
 * 视觉全部交给平台：前景色、分隔线、警告/错误色和横幅底色都从
 * [UIUtil] / [JBUI.CurrentTheme] 取，亮暗主题随 IDE 自动切换。
 * 这里只保留布局需要的数值，以及贡献层级色板这类**数据可视化**颜色。
 */
internal object MacroExpansionStyle {

    // ---------------------------------------------------------------- 窗口尺寸

    /** 弹窗推荐宽度：原型「正常宽度」档，可容纳单行元信息与完整工具栏。 */
    const val PREFERRED_WIDTH: Int = 1000

    /** 弹窗最小宽度：原型「最小宽度（保持可用性）」档。 */
    const val MINIMUM_WIDTH: Int = 320

    /** 内容区左右内边距。 */
    const val HORIZONTAL_PADDING: Int = 16

    /** 内容区上下内边距。 */
    const val VERTICAL_PADDING: Int = 12

    /** 弹窗高度上限：长展开结果不得让窗口超过此高度。 */
    const val PANEL_MAX_HEIGHT: Int = 720

    /** 信息区最大可见高度；超出的行在信息区内滚动，为代码区让出空间。 */
    const val HEADER_MAX_HEIGHT: Int = 200

    /** 代码区最小可读高度。 */
    const val EDITOR_MIN_HEIGHT: Int = 140

    /** 代码区高度上限：超出后编辑器内部滚动。 */
    const val EDITOR_MAX_HEIGHT: Int = 520

    /** 面板最小高度：信息区视口、工具栏与代码区各自保留最小空间。 */
    const val MINIMUM_PANEL_HEIGHT: Int = 480

    // ---------------------------------------------------------------- 间距

    /** 相邻信息分区之间的垂直间距。 */
    const val SECTION_GAP: Int = 10

    /** 同一行换行后的行间距。 */
    const val ROW_GAP: Int = 6

    /** 同一行内相邻控件之间的水平间距。 */
    const val ITEM_GAP: Int = 16

    /** 工具栏按钮之间的水平间距。 */
    const val TOOLBAR_GAP: Int = 6

    /** 图标与文字的间距。 */
    const val ICON_TEXT_GAP: Int = 6

    /** 信息区与工具栏之间的间距。 */
    const val HEADER_TOOLBAR_GAP: Int = 10

    // ---------------------------------------------------------------- 响应式断点

    /** 小于该宽度时按窄窗测量信息行；全部宏来源保留在纵向滚动视口中。 */
    const val TABLET_WIDTH: Int = 800

    /** 小于该宽度时工具栏改用图标按钮并把剩余动作收进溢出菜单。 */
    const val COMPACT_WIDTH: Int = 600

    // ---------------------------------------------------------------- 代码区

    /** 左缘贡献色带宽度。 */
    const val STRIPE_WIDTH: Int = 3

    /** 左缘最多并排的贡献色带列数（平台 gutter 预留 8px，两列 3px 色带刚好放下）。 */
    const val STRIPE_COLUMNS: Int = 2

    // ---------------------------------------------------------------- 语义色（随主题）

    /** 次要文字：分区标题、面包屑分隔符、层级说明。 */
    val secondaryForeground: Color
        get() = UIUtil.getContextHelpForeground()

    /** 警告文字：展开结果过期、仅含警告的诊断。 */
    val warningForeground: Color
        get() = JBUI.CurrentTheme.Label.warningForeground()

    /** 错误文字：含 ERROR 级的诊断。 */
    val errorForeground: Color
        get() = UIUtil.getErrorForeground()

    /** 分区之间的分隔线 / 代码区边线。 */
    val separator: Color
        get() = JBUI.CurrentTheme.Separator.color()

    /** 展开块映射回调用点时的行背景（原生 success 横幅色，亮暗自适应）。 */
    val callSiteLineBackground: Color
        get() = JBUI.CurrentTheme.Banner.SUCCESS_BACKGROUND

    // ---------------------------------------------------------------- 贡献层级色板

    /**
     * 贡献层级强调色：图例、左缘色带与生成文本范围共用同一主题色板。
     *
     * 用 `namedColor` 注册，主题可以覆盖；默认值保持与原型一致的蓝 / 绿 / 橙 / 紫 / 品红顺序。
     */
    private val CONTRIBUTION_ACCENTS: Array<JBColor> = arrayOf(
        JBColor.namedColor("MacroExpansion.contribution.0", JBColor(0x3574F0, 0x548AF7)),
        JBColor.namedColor("MacroExpansion.contribution.1", JBColor(0x2E8B57, 0x62B380)),
        JBColor.namedColor("MacroExpansion.contribution.2", JBColor(0xC77D00, 0xE0A45C)),
        JBColor.namedColor("MacroExpansion.contribution.3", JBColor(0x8A5CD6, 0xB79AF0)),
        JBColor.namedColor("MacroExpansion.contribution.4", JBColor(0xC2185B, 0xE07A9C)),
    )

    /** 第 [depth] 层贡献的强调色（按色板长度取模）。 */
    fun contributionAccent(depth: Int): JBColor =
        CONTRIBUTION_ACCENTS[Math.floorMod(depth, CONTRIBUTION_ACCENTS.size)]

    // ---------------------------------------------------------------- 图标（全部来自平台 / 插件资源）

    val sourceEngineIcon: Icon = AllIcons.Actions.Compile
    val sourceCacheIcon: Icon = AllIcons.General.OpenDisk
    val macroIcon: Icon = CangJieBaseResourcesIcons.MacroCangJie
    val callSiteIcon: Icon = AllIcons.General.Locate
    val elapsedIcon: Icon = AllIcons.Vcs.History
    val warningIcon: Icon = AllIcons.General.Warning
    val errorIcon: Icon = AllIcons.General.Error
    val rootIcon: Icon = AllIcons.Nodes.HomeFolder
    val drilldownIcon: Icon = AllIcons.Actions.Forward
    val openEditorIcon: Icon = AllIcons.Actions.MoveTo2
    val diffIcon: Icon = AllIcons.Actions.Diff
    val snapshotSaveIcon: Icon = AllIcons.Actions.MenuSaveall
    val snapshotCompareIcon: Icon = AllIcons.Actions.Preview
    val copyIcon: Icon = AllIcons.Actions.Copy
    val exportIcon: Icon = AllIcons.General.Export
    val executionLogIcon: Icon = AllIcons.Toolwindows.ToolWindowMessages
    val reexpandIcon: Icon = AllIcons.Actions.Refresh
    val moreIcon: Icon = AllIcons.Actions.MoreHorizontal
    val chevronDownIcon: Icon = AllIcons.General.ChevronDown
    val pluginIcon: Icon = CangJieBaseResourcesIcons.CangJie

    // ---------------------------------------------------------------- 便捷构造

    /** 次要文字标签（分区标题 / 面包屑分隔符）。 */
    fun secondaryLabel(text: String): JBLabel =
        JBLabel(text).apply { foreground = secondaryForeground }
}
