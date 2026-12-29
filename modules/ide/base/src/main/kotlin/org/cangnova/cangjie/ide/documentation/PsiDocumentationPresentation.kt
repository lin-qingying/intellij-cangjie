package org.cangnova.cangjie.ide.documentation

import com.intellij.codeInsight.navigation.fileLocation
import com.intellij.codeInsight.navigation.fileStatusAttributes
import com.intellij.navigation.ColoredItemPresentation
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.util.Iconable
import com.intellij.openapi.vfs.newvfs.VfsPresentationUtil
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.psi.PsiElement

/** 使用平台公开 builder 统一 PSI 文档展示，保留主题颜色、文件状态、容器和模块/库位置。 */
internal fun psiDocumentationPresentation(element: PsiElement, displayName: String): TargetPresentation {
    val itemPresentation = (element as? NavigationItem)?.presentation
    val file = element.containingFile?.virtualFile
    val location = file?.let { fileLocation(element.project, it) }
    val textAttributes = (itemPresentation as? ColoredItemPresentation)?.textAttributesKey?.let { key ->
        EditorColorsManager.getInstance().schemeForCurrentUITheme.getAttributes(key)
    }
    val container = itemPresentation?.locationString?.let { text ->
        CONTAINER_PATTERN.matchEntire(text)?.groupValues?.get(2) ?: text
    }
    return TargetPresentation.builder(displayName)
        .icon(element.getIcon(Iconable.ICON_FLAG_VISIBILITY or Iconable.ICON_FLAG_READ_STATUS))
        .backgroundColor(file?.let { VfsPresentationUtil.getFileBackgroundColor(element.project, it) })
        .presentableTextAttributes(textAttributes)
        .containerText(container, file?.let { fileStatusAttributes(element.project, it) })
        .locationText(location?.text, location?.icon)
        .presentation()
}

// 与平台 ItemPresentation 的容器格式一致，括号和 "in " 只属于展示装饰。
private val CONTAINER_PATTERN = Regex("(\\(in |\\()?([^)]*)(\\))?")
