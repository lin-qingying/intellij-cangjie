package org.cangnova.cangjie.ide.documentation

import com.intellij.codeInsight.navigation.targetPresentation
import com.intellij.model.Pointer
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.platform.backend.documentation.DocumentationResult
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.pom.Navigatable
import com.intellij.psi.PsiElement
import com.intellij.psi.createSmartPointer
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.documentation.html.HtmlDocumentationRenderer
import org.cangnova.cangjie.documentation.resolve.DefaultDocumentationService
import org.cangnova.cangjie.documentation.resolve.DocumentationMode
import org.cangnova.cangjie.documentation.resolve.DocumentationRequest
import org.cangnova.cangjie.documentation.resolve.DocumentationResolution
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjElement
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

    override fun computePresentation(): TargetPresentation =
        catchDocumentationFailure("presentation for ${element::class.simpleName}") {
            targetPresentation(element)
        } ?: TargetPresentation.builder(element.text).presentation()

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
                        val project = element.project
                        HtmlDocumentationRenderer(
                            project = project,
                            definitionRenderer = IdeDefinitionRenderer,
                            linkSupport = IdeLinkSupport(
                                project = project,
                                session = session,
                                useSiteFile = useSiteFile,
                                container = resolution.content.container,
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
}

/**
 * Quick Doc 降级只处理插件内部异常；取消必须原样传播给 IntelliJ。
 */
private val LOG: Logger = Logger.getInstance(CangJieDocumentationTarget::class.java)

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
