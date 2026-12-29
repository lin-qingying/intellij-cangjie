package org.cangnova.cangjie.ide.documentation

import com.intellij.codeInsight.navigation.fileLocation
import com.intellij.codeInsight.navigation.fileStatusAttributes
import com.intellij.model.Pointer
import com.intellij.navigation.ColoredItemPresentation
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.util.Iconable
import com.intellij.openapi.vfs.newvfs.VfsPresentationUtil
import com.intellij.platform.backend.documentation.DocumentationResult
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.pom.Navigatable
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.createSmartPointer
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.documentation.html.HtmlDocumentationRenderer
import org.cangnova.cangjie.documentation.resolve.DefaultDocumentationService
import org.cangnova.cangjie.documentation.resolve.DocumentationMode
import org.cangnova.cangjie.documentation.resolve.DocumentationRequest
import org.cangnova.cangjie.documentation.resolve.DocumentationResolution
import org.cangnova.cangjie.name.Name
import org.cangnova.cangjie.name.OperatorNameConventions
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjElement
import org.cangnova.cangjie.psi.packgae.CangJiePackage
import java.util.concurrent.CancellationException

/** IntelliJ DocumentationTarget 到共享文档解析与 HTML 输出的宿主适配器。 */
internal class CangJieDocumentationTarget(
    val element: PsiElement,
    private val originalElement: PsiElement?,
) : DocumentationTarget {
    override fun createPointer(): Pointer<out DocumentationTarget> {
        val elementPointer = element.createSmartPointer()
        val originalElementPointer = originalElement?.createSmartPointer()
        return Pointer {
            val pointedElement = elementPointer.dereference() ?: return@Pointer null
            CangJieDocumentationTarget(pointedElement, originalElementPointer?.dereference())
        }
    }

    /** 按平台公开 builder 保留 PSI 展示、主题颜色、容器及文件位置，不调用内部 targetPresentation。 */
    override fun computePresentation(): TargetPresentation {
        val itemPresentation = (element as? NavigationItem)?.presentation
        val rawDisplayName = itemPresentation?.presentableText
            ?: (element as? CangJiePackage)?.qualifiedName?.takeIf(String::isNotBlank)
            ?: (element as? PsiNamedElement)?.name
            ?: element.text
        val displayName = rawDisplayName.toUserFacingOperatorName()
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

    override fun computeDocumentationHint(): String? =
        computeDocumentation(DocumentationMode.HINT)

    override val navigatable: Navigatable?
        get() = element as? Navigatable

    override fun computeDocumentation(): DocumentationResult? {
        val html = computeDocumentation(DocumentationMode.FULL) ?: return null
        return DocumentationResult.documentation(html)
    }

    private fun computeDocumentation(mode: DocumentationMode): String? =
        catchDocumentationFailure("${mode.name.lowercase()} for ${element::class.simpleName}") {
            val useSiteFile = originalElement?.containingFile as? CjFile
            val project = element.project
            if (element is CangJiePackage) {
                val contextFile = useSiteFile ?: element.getPackageFiles().firstOrNull()
                return if (contextFile != null) {
                    analyze(contextFile) {
                        val resolution = with(this) {
                            DefaultDocumentationService.resolvePackageWithSession(element, mode)
                        }
                        if (resolution !is DocumentationResolution.Resolved) return@analyze null
                        HtmlDocumentationRenderer(
                            project = project,
                            definitionRenderer = IdeDefinitionRenderer,
                            linkSupport = IdeLinkSupport(
                                project = project,
                                session = this,
                                useSiteFile = contextFile,
                                container = resolution.content.container,
                                contextElement = resolution.targetElement,
                            ),
                        ).render(resolution.content)
                    }
                } else {
                    val resolution = DefaultDocumentationService.resolvePackage(element, mode)
                    if (resolution !is DocumentationResolution.Resolved) return null
                    HtmlDocumentationRenderer(
                        project = project,
                        definitionRenderer = IdeDefinitionRenderer,
                        linkSupport = null,
                    ).render(resolution.content)
                }
            }

            val cangjieElement = element as? CjElement ?: return null
            analyze(useSiteFile ?: cangjieElement) {
                val session = this
                val request = DocumentationRequest(
                    element = element,
                    origin = originalElement,
                    useSiteFile = useSiteFile,
                    mode = mode,
                )
                when (val resolution = with(session) { DefaultDocumentationService.resolve(request) }) {
                    is DocumentationResolution.Resolved -> {
                        HtmlDocumentationRenderer(
                            project = project,
                            definitionRenderer = IdeDefinitionRenderer,
                            linkSupport = IdeLinkSupport(
                                project = project,
                                session = session,
                                useSiteFile = useSiteFile,
                                container = resolution.content.container,
                                contextElement = resolution.targetElement,
                            ),
                        ).render(resolution.content)
                    }

                    DocumentationResolution.NotTarget,
                    DocumentationResolution.MissingUseSiteContext,
                    DocumentationResolution.SymbolRecoveryFailed,
                    -> null
                }
            }
        }

    private companion object {
        // 与平台 ItemPresentation 的容器格式一致，括号和 "in " 只属于展示装饰。
        val CONTAINER_PATTERN = Regex("(\\(in |\\()?([^)]*)(\\))?")
    }
}

/**
 * Quick Doc 降级只处理插件内部异常；取消必须原样传播给 IntelliJ。
 */
private val LOG: Logger = Logger.getInstance(CangJieDocumentationTarget::class.java)

private fun String.toUserFacingOperatorName(): String {
    if (!startsWith("*operator_")) return this
    return OperatorNameConventions.TOKENS_BY_OPERATOR_NAME[Name.identifier(this)] ?: this
}

private inline fun <T> catchDocumentationFailure(description: String, block: () -> T): T? =
    try {
        block()
    } catch (e: ProcessCanceledException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        if (e is Exception || e is AssertionError) {
            LOG.warn("CangJie quick doc failed: $description", e)
            null
        } else {
            throw e
        }
    }
