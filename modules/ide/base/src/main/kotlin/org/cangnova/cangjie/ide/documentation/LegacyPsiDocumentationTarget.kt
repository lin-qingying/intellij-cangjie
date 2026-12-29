package org.cangnova.cangjie.ide.documentation

import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.codeInsight.documentation.DocumentationManager
import com.intellij.codeInsight.navigation.SingleTargetElementInfo
import com.intellij.lang.documentation.CompositeDocumentationProvider
import com.intellij.lang.documentation.DocumentationProvider
import com.intellij.lang.documentation.DocumentationProviderEx
import com.intellij.lang.documentation.ExternalDocumentationProvider
import com.intellij.model.Pointer
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.FileStatusManager
import com.intellij.openapi.vfs.newvfs.ArchiveFileSystem
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.platform.backend.documentation.DocumentationResult
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.pom.Navigatable
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.createSmartPointer
import com.intellij.psi.search.scope.packageSet.NamedScopesHolder
import com.intellij.psi.search.scope.packageSet.PackageSetBase
import com.intellij.ui.ColorUtil
import com.intellij.ui.FileColorManager
import com.intellij.util.text.DateFormatUtil
import org.jsoup.Jsoup
import java.awt.Image
import java.awt.Color
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.function.Supplier

/**
 * 把公开的 legacy DocumentationProvider 协议接入现代 DocumentationTarget。
 *
 * 现代 PSI provider 仍优先处理自己的语言；此边界负责其它语言已有的 legacy 文档、
 * 外部获取、图片、文件信息与指针生命周期，不调用平台内部 target 工厂。
 */
internal class LegacyPsiDocumentationTarget(
    private val element: PsiElement,
    private val originalElement: PsiElement?,
) : DocumentationTarget {
    override fun createPointer(): Pointer<out DocumentationTarget> {
        val targetPointer = element.createSmartPointer()
        val sourcePointer = originalElement?.createSmartPointer()
        return Pointer {
            val target = targetPointer.dereference() ?: return@Pointer null
            val source = if (sourcePointer == null) null else sourcePointer.dereference() ?: return@Pointer null
            LegacyPsiDocumentationTarget(target, source)
        }
    }

    override val navigatable: Navigatable?
        get() = element as? Navigatable

    override fun computePresentation(): TargetPresentation {
        val presentation = (element as? NavigationItem)?.presentation
        val name = presentation?.presentableText ?: (element as? PsiNamedElement)?.name ?: element.text
        return psiDocumentationPresentation(element, name)
    }

    override fun computeDocumentationHint(): String? =
        SingleTargetElementInfo.generateInfo(element, originalElement, element !== originalElement && element !== originalElement?.parent)

    override fun computeDocumentation(): DocumentationResult? {
        val provider = DocumentationManager.getProviderFromElement(element, originalElement)
        val context = element.getUserData(DocumentationManager.ORIGINAL_ELEMENT_KEY)?.element ?: originalElement
        val parts = provider.getDocumentationParts(element, context)
        val fileDescription = (element as? PsiFileSystemItem)?.let(::fileDescription)
        val html = if (parts == null) fileDescription else parts.doc + fileDescription.orEmpty()
        val urls = provider.getUrlFor(element, context).orEmpty()
        val local = html?.let { text ->
            documentation(provider, text + DocumentationManager.getExternalLinks(null, urls)?.toString().orEmpty(), parts?.definitionDetails)
        }
        if (provider !is ExternalDocumentationProvider || urls.isEmpty()) return local

        val pointer = createPointer()
        return DocumentationResult.asyncDocumentation(Supplier {
            for (url in urls) {
                ProgressManager.checkCanceled()
                val target = ReadAction.compute<DocumentationTarget?, RuntimeException> { pointer.dereference() }
                    as? LegacyPsiDocumentationTarget ?: return@Supplier null
                val external = provider.fetchExternalDocumentation(target.element.project, target.element, listOf(url), false)
                    ?: continue
                // 网络获取不持读锁；返回后重新恢复 PSI，并在读动作内解析 provider 的本地图片。
                return@Supplier ReadAction.compute<DocumentationResult.Documentation?, RuntimeException> {
                    val current = pointer.dereference() as? LegacyPsiDocumentationTarget ?: return@compute null
                    current.documentation(provider, external, null).externalUrl(url)
                }
            }
            local
        })
    }

    private fun documentation(provider: DocumentationProvider, html: String, details: String?): DocumentationResult.Documentation {
        val providers = if (provider is CompositeDocumentationProvider) provider.allProviders else listOf(provider)
        val images = LinkedHashMap<String, Image>()
        for (source in Jsoup.parse(html).select("img[src]").eachAttr("src").distinct()) {
            ProgressManager.checkCanceled()
            val image = providers.asSequence().filterIsInstance<DocumentationProviderEx>()
                .mapNotNull { it.getLocalImageForElement(element, source) }.firstOrNull()
            if (image != null) images[source] = image
        }
        return DocumentationResult.documentation(html).definitionDetails(details).images(images)
    }

    /** 文件文档读取公开 VFS、文件属性、命名作用域与 VCS 协议，保留旧文档的完整文件说明。 */
    private fun fileDescription(item: PsiFileSystemItem): String? {
        val sourceFile = item.virtualFile ?: return null
        val archiveSystem = sourceFile.fileSystem as? ArchiveFileSystem
        val file = if (item is PsiDirectory && archiveSystem?.getRootByEntry(sourceFile) == sourceFile) {
            requireNotNull(archiveSystem.getLocalByEntry(sourceFile)) { "归档根必须对应本地归档文件：$sourceFile" }
        } else sourceFile
        val index = ProjectFileIndex.getInstance(item.project)
        val properties = linkedMapOf("Path" to file.presentableUrl, "Project" to item.project.name)
        val textColors = mutableMapOf<String, Color>()
        val backgrounds = mutableMapOf<String, Color>()
        index.getModuleForFile(sourceFile)?.let { properties["Module"] = it.name }
        val libraries = index.getOrderEntriesForFile(sourceFile).filterIsInstance<LibraryOrderEntry>()
            .mapNotNull(LibraryOrderEntry::getLibraryName).distinct()
        if (libraries.isNotEmpty()) properties["Libraries"] = libraries.joinToString(", ")
        val status = FileStatusManager.getInstance(item.project).getStatus(file)
        if (status != FileStatus.NOT_CHANGED && status != FileStatus.SUPPRESSED) {
            properties["VCS status"] = status.text
            status.color?.let { textColors["VCS status"] = it }
        }
        val colorManager = FileColorManager.getInstance(item.project)
        colorManager.getRendererBackground(sourceFile)?.let { background ->
            for (holder in NamedScopesHolder.getAllNamedScopeHolders(item.project)) {
                val scope = holder.scopes.firstOrNull { scope ->
                    val value = scope.value
                    value is PackageSetBase && value.contains(sourceFile, item.project, holder) &&
                        colorManager.getScopeColor(scope.scopeId) == background
                } ?: continue
                properties["Scope"] = scope.presentableName
                backgrounds["Scope"] = background
                break
            }
        }
        if (!file.isDirectory) {
            val type = file.fileType
            val language = item.language.displayName
            properties["Type"] = type.displayName +
                if (type.isBinary || type.displayName == language) "" else " ($language)"
            properties["Size"] = StringUtil.formatFileSize(file.length)
        }
        properties["Modified"] = DateFormatUtil.formatDateTime(file.timeStamp)
        // 只有原生 LocalFileSystem 提供 NIO 路径；Temp/remote VFS 仍通过公开 VFS 展示其文件元数据。
        if (file.fileSystem is LocalFileSystem) {
            val attributes = Files.readAttributes(file.toNioPath(), BasicFileAttributes::class.java)
            properties["Created"] = DateFormatUtil.formatDateTime(attributes.creationTime().toMillis())
        }
        val labels = mapOf(
            "Size" to CodeInsightBundle.message("documentation.file.size.label"),
            "Type" to CodeInsightBundle.message("documentation.file.type.label"),
            "Modified" to CodeInsightBundle.message("documentation.file.modification.datetime.label"),
            "Created" to CodeInsightBundle.message("documentation.file.creation.datetime.label"),
            "Scope" to CodeInsightBundle.message("documentation.file.scope.label"),
            "VCS status" to CodeInsightBundle.message("documentation.file.vcs.status.label"),
        )
        return buildString {
            append("<div class='content'><table>")
            for ((name, value) in properties) {
                append("<tr><td>").append(StringUtil.escapeXmlEntities(labels[name] ?: name)).append("</td><td><span style='")
                textColors[name]?.let { append("color:#").append(ColorUtil.toHex(it)).append(';') }
                backgrounds[name]?.let { append("background-color:#").append(ColorUtil.toHex(it)).append(';') }
                append("'>").append(StringUtil.escapeXmlEntities(value)).append("</span></td></tr>")
            }
            append("</table></div>")
        }
    }
}
